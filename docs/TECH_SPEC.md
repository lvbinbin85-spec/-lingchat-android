# 夏小集技术方案（以当前源码为准）

最后核对：2026-12-12。当前公开 Android 正式版本为 0.9.56（versionCode 75）；自动设备会话候选版本为 0.9.57（versionCode 76），处于 PR #27，尚未部署。

## Android 客户端

- Kotlin + Jetpack Compose + Material 3；compileSdk/targetSdk/minSdk 以 app/build.gradle.kts 为准。
- 应用包名：com.lingchat.app。
- 当前发布功能覆盖账号、好友、会话、媒体、动态、收藏、AI、小说阅读入口、推送和一对一通话。
- 媒体聊天支持比例自适应缩略图、全屏图片/视频查看和保存原始文件到 Android MediaStore。
- 登录会话保存于 Android Keystore AES-GCM 加密的 SharedPreferences 记录。
- Android 使用一个稳定的 installation UUID 标识当前 app 安装实例；该 UUID 不是认证秘密，但用来绑定独立会话和 FCM token。
- WorkManager 候选改动会每日恢复/续期当前安装会话并自动 upsert FCM Token；最多延迟 4 小时随机抖动，避免设备群体在同一分钟集中访问。

## Backend

- Node.js 22 + Fastify + TypeScript。
- PostgreSQL 16 + Prisma；数据库托管于 Neon。
- 密码使用 bcrypt 哈希；接口请求校验使用 Zod；安全包含 Helmet、CORS、速率限制。
- REST API 覆盖账号、用户、好友、会话、消息、已读/删除/撤回、动态、收藏、小说、媒体和 AI。
- WebSocket 用于实时消息和 P2P 通话信令。

## 认证与安装实例会话

### 当前正式版 0.9.56

- access JWT 当前有效期为 7 天。
- 没有长期 refresh token；已登录设备本地保存的 JWT 会在到期后失效。
- 0.9.56 的现有 Keystore 加密只保护本机 bearer token 静态存储，不等于服务器长期登录会话。

### 候选版 0.9.57 / PR #27

- AuthSession 表按 (userId, deviceId) 唯一；没有用户设备数上限。每台 app 安装实例持有自己的 session ID 和 refresh token。
- 登录/注册返回 access JWT（30 天）及高熵随机 refresh token；数据库只存 refresh token 的 SHA-256 哈希。
- refresh token 每次使用后原子轮换；成功续期把会话有效期延长至未来 365 天（滚动有效期）。
- access JWT 带 sid，每次 REST 认证会验证服务端会话仍存在、未撤销且未过期。WebSocket 握手也验证会话；登出会关闭当前 sid 的实时 socket。
- 旧版设备升级时，如果本地旧 7 天 JWT 仍有效，/v1/auth/session/upgrade 可以静默换为新会话；如果已经过期，设备必须重新完成一次身份验证。
- 全新安装首次使用仍需账号密码或未来加入的可信设备授权；不可能安全地在没有身份凭据时自动进入账号。
- WorkManager 每日续期并登记当前安装 FCM token，网络需可用；任务增加 0–4 小时随机初始延迟并在暂时性失败时退避重试。
- 用户退出只撤销当前安装会话、移除该安装 FCM token 并关闭当前设备的 WebSocket；同账号其他安装会话继续有效。
- WorkManager 与 UI 在一个 app 进程内由同步锁防止同一个 refresh token 同时轮换；服务端采用 compare-and-swap 条件更新，拦截重放与并发旧 token 请求。

## 推送与多设备

- FCM token 每个安装实例不同；数据库 PushDevice.token 唯一并按 userId 建索引。0.9.57 候选 schema 还为 PushDevice 增加 deviceId，并以 userId + deviceId 唯一；新版本 Token 登记会校验 bearer JWT 的 sid 和 AuthSession 设备 ID，阻止安装间 Token 误绑定。
- 服务端没有每账号 2 台/10 台硬限制，向所有有效 token fan-out；上游发送采用有界并发，不因设备数增大而创建无上限 Promise.all。
- Android 设置页隐藏设备登记技术入口，登记由登录、前台恢复、FCM token rotation 和 WorkManager 自动维护。
- Android 13+ 的 POST_NOTIFICATIONS 仍由操作系统管理；不能静默绕过权限。
- 当前 Render Free 单实例没有多实例 WebSocket 广播一致性，也未证明 1000 台同时在线容量。扩展时需要 Redis Pub/Sub 或等价跨实例总线、共享通话活动状态、后台队列和更大数据库连接池。

## 生产拓扑

- Render Web Service：xiaxiaoji-api-difc，https://xiaxiaoji-api-difc.onrender.com，Singapore，Free 单实例。
- Neon：xiaxiaoji-db，PostgreSQL 16，AWS Singapore。
- S3 兼容对象存储：由 Render 环境变量配置，桶应为私有。
- FCM：Firebase Cloud Messaging；服务端用 Firebase HTTP v1。

## 媒体、AI 与小说

- 上传通过服务端签发短时 HMAC 上传票据和 S3 兼容存储；下载受 JWT 和对象权限校验。
- Android 图片/视频预览与服务端上传均有当前 100 MiB 边界，具体以代码常量和 server route 为准。
- AI Chat、图片和可选视频任务由服务端供应商配置控制；视频生成可能产生费用。
- 小说书架、阅读进度及 API 已实现；七猫入口使用官方中文网页免费筛选页，不代表七猫免费小说 App 全库接入。

## 未完成或有限制

- SMS/email OTP、手机号/邮箱所有权验证没有接入。
- 真实钱包/支付/转账未接入。
- 端到端加密尚未实现。
- 群组通话与屏幕共享不属于当前已验收的一对一通话能力。
- Render Free/Neon Free 未完成 1000 台并发容量测试。
- 双设备/不同运营商、后台推送、屏幕锁定、实时视频和音频仍需真实设备验收。

## 相关文档

- 部署：docs/DEPLOYMENT.md
- 外部服务：docs/EXTERNAL_SERVICES.md
- 推送：docs/PUSH_NOTIFICATION_AUDIT.md
- 自动设备会话：docs/AUTH_SESSION_ARCHITECTURE.md
- 通话：docs/direct-call-reliability-audit.md、docs/RTC_CROSS_NETWORK_ACCEPTANCE.md
