# 夏小集推送链路与自动设备登记审计

最后核对：2026-12-12。当前公开版为 0.9.56；长期安装会话和每日自动续期处于 0.9.57 / PR #27，尚未部署。

## 设计原则

夏小集按“安装实例”管理设备，而不是按固定两台手机设计。数据库没有每账号两台/十台等硬上限；每个 Android 安装实例都有自己的 Firebase Messaging token 和登录会话。同一个账号可在任意数量设备上分别登录和接收消息/来电推送。

“代码没有设备数量上限”不代表当前 Render Free 单实例和 Neon Free 连接池已通过 1000 台同时在线压力测试。扩容还需要跨实例 WebSocket 消息广播、通话状态共享、队列、连接池和容量监控。

## 已发布的自动推送行为（0.9.55/0.9.56）

- 用户登录后自动登记当前 FCM Token。
- 应用回到前台时自动重新核验/补登记。
- Firebase onNewToken 会自动更新 Token，并安排 WorkManager 网络恢复重试。
- 设置页不显示“重新登记本机推送设备”或逐台服务器核验按钮；用户只管理消息通知偏好和 Android 系统通知权限。
- 服务端 PushDevice 通过 token 唯一键 upsert；FCM fan-out 遍历该账号所有有效 token，并使用有界并发发送。

## 候选长期会话（0.9.57 / PR #27）

- AuthSession 记录每个安装实例的独立 refresh session，唯一键为 userId + deviceId，没有用户设备数上限。
- PushDevice 增加 deviceId 绑定，唯一键为 userId + deviceId；新版本登记必须携带当前 sid 对应的 deviceId。旧 Token 轮换只替换当前安装记录，单设备退出只删除该 deviceId 的 Token。
- 登录后返回 30 天 access JWT 与高熵 refresh token；数据库只存 refresh token 哈希。
- 每次 refresh 轮换 refresh token，滚动有效期为 365 天；访问 JWT 包含 session ID，撤销会话后新 REST 请求和 WebSocket 握手会拒绝该令牌。
- WorkManager 每日自动续期当前设备会话并 upsert 当前 FCM Token，初次运行按安装实例加入 0–4 小时随机抖动；暂时性失败退避重试。
- 旧版本已登录设备仅在旧 7 天 JWT 尚有效时可以静默升级；过期旧会话必须重新完成一次身份验证。
- 新设备首次安装必须先完成账号验证；首次验证后会自动维持登录，不要求用户再手动登记推送。
- 单设备退出时只撤销该安装 session、删除该安装的 FCM token、关闭该安装的 WebSocket；同账号其他设备不受影响。

## Android 系统通知权限

Android 13 及以上要求用户授予 POST_NOTIFICATIONS 权限。应用不能绕过系统权限或默认静默开启通知。若用户拒绝授权，服务器可能成功发送 FCM，但系统不一定显示通知。

## 服务端送达链路

- Firebase 服务端使用 HTTP v1 service account。
- 注册设备接口把 token 与已认证 userId 关联；没有使用客户端传入的任意 userId 来决定归属。
- 消息/来电推送读取该账号所有有效 token。
- FCM 明确返回 UNREGISTERED/404 时才清理失效 token；其他短时错误不轻易删除。
- 后台来电提示仍须客户端通过认证的 incoming call API 核验 callId 和 conversationId。
- 设备 token 登记成功并不等于 OS 展示成功；厂商后台限制、Google Play 服务、网络和通知权限都会影响送达。

## 验收状态

- Backend CI 已覆盖注册/登录后多个独立 bearer session 的限流隔离；PR #27 增加同账号两个安装 ID 的 refresh token 轮换、重放拒绝、单设备 logout 与另一设备存活测试。
- 此 CI 是服务端模拟测试，不等于 100 或 1000 台真实手机的并发压测。
- 仍需真实设备升级 0.9.56 -> 0.9.57，核验旧 JWT 静默升级、设备 Token 自动登记、锁屏/后台/进程终止推送和退出只影响当前设备。

## 相关文档

- 自动设备会话：docs/AUTH_SESSION_ARCHITECTURE.md
- 技术方案：docs/TECH_SPEC.md
- 部署：docs/DEPLOYMENT.md
