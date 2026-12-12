# 夏小集自动设备会话架构（0.9.57 候选）

最后核对：2026-12-12。当前正式版为 0.9.56 / versionCode 75。本方案在 0.9.57 / versionCode 76 候选 PR #27 中，尚未合并、部署或发布。

## 目标

- 不为账号设置“两台”“十台”等设备数量上限。
- 每次安装独立设备 ID、独立登录会话、独立 FCM Token。
- 已验证过的设备自动恢复登录；会话在后台自动续期。
- 用户不需要手动登记推送设备。
- 某台设备退出或被撤销，不影响同账号其他设备。
- 新安装首次使用仍必须完成身份验证；之后保持登录。

## 核心数据模型

`AuthSession` 表字段：
- id：服务端会话 ID。
- userId：账号 ID。
- deviceId：Android 安装实例生成的稳定 UUID。
- refreshTokenHash：refresh token 的 SHA-256 哈希，服务端不保存原始 token。
- expiresAt：滚动会话过期时间。
- lastUsedAt、createdAt、updatedAt。
- revokedAt：该安装会话被撤销的时间。

约束：
- UNIQUE(userId, deviceId)：同一账号在同一安装实例上保持一个活动会话；不同设备可各自存在。
- UNIQUE(refreshTokenHash)：禁止两个会话复用同一 refresh token。
- 没有按 userId 统计设备数并拒绝新增设备的字段或逻辑。

`PushDevice` 继续以 FCM token 唯一，按 userId 建索引；一台安装的 token 轮换时只更新对应 Token 记录。

## 登录与续期生命周期

### 新安装首次登录

1. Android 本地生成 installation UUID。
2. 用户完成账号/密码登录或注册。
3. 客户端把 UUID 发送给 API。
4. Server 创建/更新该账号 + 安装 ID 的 AuthSession。
5. Server 返回 30 天 access JWT、随机 refresh token、session ID 和设备 ID。
6. Android 把完整会话写入 Android Keystore AES-GCM 加密的会话记录。
7. Android 自动取得 FCM Token 并登记；WorkManager 后台维护。

### 已登录设备冷启动或回到前台

1. 从 Keystore 加密数据恢复账号会话。
2. 如果 refresh token/session ID 尚无（旧版升级），调用 `POST /v1/auth/session/upgrade`，用当前仍有效的旧 JWT 静默升级。
3. 如果是新会话，调用 `POST /v1/auth/refresh`。
4. Server 校验 refresh token 哈希和 session ID/device ID 后，原子轮换 refresh token，延长 365 天滚动有效期并返回新 access JWT。
5. Android 安全保存新凭据，随后恢复 REST/WebSocket 和推送登记。

旧版 0.9.56 的访问 JWT 有效期为 7 天。只有尚未过期时才能无密码静默升级；若它已过期，设备必须重新完成一次身份验证。这是安全边界，不应绕过。

### 后台维护

- 登录、恢复会话、回到前台时安排立即 Token 登记。
- 每日 WorkManager 唯一任务先刷新当前安装会话，再取得最新 FCM Token 并 upsert。
- 每个安装实例有 0–4 小时初始抖动，避免大量新设备同时刷新。
- 网络断开、超时、429 或 5xx 时使用指数退避；不清除仍可用的本地加密会话。
- Worker 输入数据不保存 bearer/refresh token 或 userId；执行时从 Keystore 读取当前会话，避免账号切换后旧任务登记错账号。
- FCM onNewToken 仍会触发即时更新；周期任务是自愈补充。

## 单设备退出与会话撤销

1. 当前安装发送当前 sessionId、deviceId、refreshToken 和自身 FCM Token。
2. Server 只撤销匹配的 AuthSession。
3. Server 删除当前会话关联的 FCM Token。
4. Server 关闭当前 sessionId 对应的 WebSocket。
5. 同账号其他 session、FCM Token 和 WebSocket 保持有效。
6. Android 清除本地当前会话并停止该安装的 WorkManager 唯一任务。

## 安全要求

- refresh token 使用随机 48 字节值；数据库只存 SHA-256 哈希。
- refresh token 每次使用后轮换；旧 token 重放返回 401。
- refresh update 使用条件更新 compare-and-swap；并发使用同一旧 refresh token 时只允许一个请求成功。
- 新 access JWT 带 sid；REST 和 WebSocket 都检查 sid 对应会话是否仍有效。
- Keystore 解密失败时 fail closed；不回退到明文存储。
- 不在 WorkManager input、日志或 analytics 写入任何 token。
- 新安装首登仍需密码/可信设备批准；不做无凭据自动登录。

## 容量与扩展

代码层面没有用户设备数量上限；推送 fan-out 使用有界并发，所有有效设备 Token 仍会遍历发送。但这不等于基础设施已通过 1000 台并发压力测试。

当前生产环境为 Render Free 单实例与 Neon Free。要可靠支持大规模并发，需要：
- 多实例 WebSocket 通过 Redis Pub/Sub 或等价事件总线同步。
- 将通话活动状态和信令协调迁出单进程 Map。
- 引入持久任务队列，针对 FCM fan-out 做背压、重试和失效 Token 清理。
- 评估 Neon 连接池上限、事务竞争、索引和数据库吞吐。
- 对注册/恢复/刷新/推送/实时连接执行 100、500、1000 安装实例压力测试并制定服务容量配置。

## CI 与验收

候选 PR 添加的自动测试应覆盖：
- 同一账号两个或更多安装 ID 可同时登录，得到不同 session ID 和 refresh token。
- 其中一个安装刷新时另一个不受影响。
- refresh token 轮换后旧 token 不能重放。
- 登出一个安装后该安装 access token 失效，其他安装仍可访问。
- 不同安装分别登记 FCM Token，推送 fan-out 发送给该账号所有有效 Token。
- 两个会话共享同一公网 IP 时，速率限制按会话隔离。

CI 通过不等于真实设备验收。发布后还需验证：
- 0.9.56 -> 0.9.57 的未过期会话静默升级。
- 已过期的旧 JWT 要求一次重新认证。
- FCM Token 自动登记、轮换、后台重试。
- 单设备登出不影响其他设备。
- Android 锁屏/后台/进程终止通知。
