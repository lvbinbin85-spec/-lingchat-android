# 夏小集技术方案（以当前源码为准）

最后核对：2026-12-12。当前公开 Android 版本为 0.9.54（versionCode 73）；工作分支为 feature/one-to-one-only。

## Android 客户端

- Kotlin + Jetpack Compose + Material 3；compileSdk/targetSdk/minSdk 以 app/build.gradle.kts 为准。
- 应用包名：com.lingchat.app。
- 当前发布功能覆盖账号、好友、会话、媒体、动态、收藏、AI、小说阅读入口、推送和一对一通话。
- 媒体聊天支持比例自适应缩略图、全屏图片/视频查看和保存原始文件到 Android MediaStore。
- 正式 APK 使用 GitHub Actions 中托管的长期签名密钥生成；发布前验证证书指纹和 APK 哈希。
- 0.9.54 已包含 Android Keystore AES-GCM 登录会话加密与旧 SharedPreferences 明文会话的一次性迁移；FCM 设备登记、Token 轮换、通知偏好和来电校验统一使用加密会话读取器。仍需在真实设备上验证升级迁移、后台推送和重新登录行为。

## Backend

- Node.js 22 + Fastify + TypeScript。
- PostgreSQL 16 + Prisma；数据库托管于 Neon。
- 认证：JWT bearer token（当前访问令牌有效期为 7 天）和 bcrypt 密码哈希。
- 请求校验：Zod；基础安全包含 Helmet、CORS 配置、全局/路由级速率限制。
- REST API 覆盖账号、用户、好友、会话、消息、已读/删除/撤回、动态、收藏、小说、媒体和 AI。
- WebSocket 用于实时消息和 P2P 通话信令。

## 生产拓扑（最近核验）

- Render Web Service：xiaxiaoji-api-difc，https://xiaxiaoji-api-difc.onrender.com，Singapore，Free 单实例。
- Neon：xiaxiaoji-db，AWS Singapore，PostgreSQL 16；生产默认分支为 main。
- S3 兼容对象存储：由 Render 环境变量配置，桶应为私有。
- FCM：Android Google Services 配置已在仓库发布流程中校验；服务端使用 Firebase HTTP v1。
- AI：服务端当前实现直接调用 Agnes API。Neon AI Gateway 虽在 Neon 项目侧启用，当前代码没有通过它发送模型请求；当前代码也未使用 OPENAI_API_KEY。

## 认证与本地数据

- 登录与注册走云端 API，不是本机演示账号。
- 注册标识是用户提供的账号标识；尚无 SMS/email OTP，不能证明手机号码或邮箱归属。
- 访问令牌有效期 7 天，当前没有 refresh-token/会话吊销列表；退出登录会尝试取消本机 FCM 设备登记并清除本地会话。
- 当前分支将 bearer token 与会话资料存为 Android Keystore AES-GCM 加密数据；旧明文 SharedPreferences 会话在首次加载时迁移。需注意 FCM 服务也必须通过同一加密会话读取器获取 token/用户 ID，不能直接读取旧明文键。
- 应用 Manifest 设置 allowBackup=false。聊天本地缓存仍属于应用私有数据，尚不是端到端加密存储。

## 媒体

- 上传通过服务端签发短时 HMAC 上传票据和 S3 兼容存储；下载受 JWT 和对象权限校验。
- Android 客户端当前媒体预览上限为 100 MiB；具体上传大小限制以 server route 与存储配置为准。
- 图片/视频保存通过 MediaStore，保存的是原始缓存文件，而非聊天缩略图。
- 不宣称端到端加密；上传/下载使用 HTTPS，服务端可访问存储对象以完成消息分发。

## 推送

- Android 使用 Firebase Messaging token，应用在前台/重新启动时登记，Firebase token 轮换时尝试重新登记。
- Server 为用户已登记设备 token 发送消息和来电通知；通知受系统权限、省电策略、Firebase 项目配对和网络影响。
- 每个需要接收推送的设备必须单独安装、登录并成功登记。服务端设备 token 表以 token 唯一。
- 推送不能只通过 CI 证明；需要真实设备锁屏/后台/进程终止状态验收。

## 通话

- 当前产品范围是一对一通话。
- Android 有 P2P WebRTC 与 Cloudflare/LiveKit 相关实现；服务端持久化通话记录、签发受限信令票据，短期活动信令仍使用单实例进程状态。
- ICE 可从 RTC_ICE_SERVERS_JSON 配置；否则代码默认使用 Cloudflare STUN。若 Cloudflare TURN 密钥存在，服务端尝试生成短期 TURN 凭证；只有月度 egress 监控在最近 10 分钟内健康且未阻断才允许使用 TURN，否则回退 STUN。
- Cloudflare SFU 单独受 CLOUDFLARE_REALTIME_ENABLED、CLOUDFLARE_SFU_USAGE_MONITOR_CONFIRMED 和服务凭据门控。
- 不能把“对方已接听”或 ICE connected 单独当成视频/音频可播放的证明。必须检查双方轨道、解码帧、EGL/TextureView 首帧和实际声音。
- P2P 当前仍受 NAT、运营商网络、后台限制影响；需要双手机真实验收。

## AI 与小说

- AI Chat、图片和视频任务由服务端 API 控制；视频可能产生供应商费用，依赖环境开关和供应商账号额度。
- 书架、阅读进度和章节 API 已实现，但生产数据库审计时 NovelBook 记录为 0。
- 七猫入口使用官方七猫中文网页的免费筛选入口在 Android WebView 内呈现；不代表七猫免费小说 App 全库接入，也不解锁会员内容。
- 目前没有正式取得七猫、番茄、起点、百度阅读或盐言故事的第三方全库 API/阅读授权。不能用爬取或绕过访问控制补齐。

## 不承诺的能力

- 没有 SMS/email 身份所有权验证、真实支付/钱包、端到端加密。
- 部分发现/屏幕共享/群组通话入口仍是占位或尚未接入完整业务。
- Render Free 单实例不是生产 SLA；当前不具备多实例 WebSocket 广播一致性。
- 未完成中国移动/联通/电信/广电全量网络矩阵的双端视频通话认证测试。

## 相关文档

- 部署：docs/DEPLOYMENT.md
- 外部服务：docs/EXTERNAL_SERVICES.md
- 推送：docs/PUSH_NOTIFICATION_AUDIT.md
- 通话：docs/direct-call-reliability-audit.md、docs/RTC_CROSS_NETWORK_ACCEPTANCE.md
- 本轮审计：docs/QUALITY_AUDIT_2026-12.md
