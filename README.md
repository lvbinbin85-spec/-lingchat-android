# 夏小集（Xia Xiao Ji）

夏小集是 Android 社交通讯应用，定位为即时通讯、社交空间与 AI 助手融合。品牌口号：**不求满世界相识，只愿一颗真心相知。**

## 当前正式版本与候选改动

- 当前公开 Android 正式版：**0.9.56（versionCode 75）**。
- 正在审查的候选版本：**0.9.57（versionCode 76）**，PR #27：自动设备会话、长期自动登录与推送自愈。
- 候选代码尚未合并到生产分支，也尚未生成 0.9.57 APK；不得把 PR 代码说成用户已经安装的功能。
- 包名：com.lingchat.app。
- Android 工作分支：feature/one-to-one-only；会话候选分支：feature/automatic-device-sessions。
- 生产 API：Render 服务 xiaxiaoji-api-difc，地址 https://xiaxiaoji-api-difc.onrender.com。
- 数据库：Neon PostgreSQL 项目 xiaxiaoji-db，AWS Singapore 区域。
- 生产 Render 当前为 Free 单实例；没有 1000 台同时活跃设备的 SLA 或容量验收。

## 已实现的主要能力

- 云端账号注册/登录、个人资料、用户搜索、好友申请与好友管理。
- 单聊和群聊、消息历史、文字/图片/视频/语音/文件消息、消息搜索、已读状态、撤回和个人删除。
- WebSocket 实时消息同步与断线重连；FCM 消息和来电推送已接入。
- 每个安装实例登录后自动登记自己的 FCM Token；应用恢复、Token 轮换和网络恢复时自动补登记/重试，设置页不要求手动登记设备。
- 同一账号可关联多个安装实例；消息和来电会发送到该账号所有仍有效的设备 Token，不按“两台设备”设上限。
- 动态、点赞、评论、个人收藏和个人主页。
- 一对一语音/视频通话代码、持久化通话记录、P2P WebRTC 信令、ICE 配置和可选的 Cloudflare TURN/SFU 路径。
- 私有 S3 兼容媒体存储、受鉴权的上传/下载接口。
- AI 问答、总结/翻译/智能回复、AI 图片生成和可选 AI 视频任务接口。
- 小说书架、阅读进度及站内阅读页面；目前七猫入口打开七猫中文网官方免费筛选网页，不等于七猫免费小说 App 的完整书库。

## 0.9.57 候选：自动设备会话

- 每个安装实例生成稳定 UUID；服务端 AuthSession 以 userId + deviceId 保存独立会话，没有每账号 2 台/10 台之类硬上限。
- 访问 JWT 30 天，refresh token 使用高熵随机值、仅存 SHA-256 哈希，并在每次续期时轮换；会话采用 365 天滚动有效期。
- 已登录旧设备在旧 7 天 JWT 仍有效时，可以静默升级；若旧 JWT 已经过期，必须重新验证一次。
- Android 启动时自动恢复会话，WorkManager 每日续期并自动登记 FCM Token；临时网络错误按退避策略重试。
- 单设备退出只撤销当前安装会话和当前安装 FCM Token，不会让同账号其他设备退出。
- 这些候选改动正在 PR #27 接受 CI 验证，未进入正式 APK 前不应视为生产已启用。

## 明确尚未完成或有限制的能力

- **账号验证**：注册支持账号标识和密码，但没有短信验证码、邮箱验证码或手机号/邮箱所有权验证。
- **端到端加密**：目前没有端到端加密协议；服务端为实现消息同步而处理消息内容。
- **支付/钱包**：真实钱包、转账、收付款和支付渠道未接入。
- **群组通话/屏幕共享**：部分入口仍为占位或未接入完整服务；当前通话开发范围是一对一语音/视频。
- **自动登录边界**：全新安装首次使用仍须完成账号身份验证；之后可自动保持会话。无密码、无可信设备批准就让新设备进入某个账号是不安全的。
- **多设备容量**：代码/数据库不设置每账号设备数上限，但目前 Render Free 单实例/Neon Free 连接池并未通过 1000 台并发压测。扩容需共享 WebSocket 广播、通话活动状态、队列和数据库连接池。
- **推送送达**：每台设备必须完成首次身份验证并成功自动登记自己的 FCM Token。Android 13+ 仍需用户授予系统通知权限；厂商省电策略、Google Play 服务和网络会影响送达。
- **小说版权**：生产数据库此前审计时没有授权书目；不抓取、不破解、不解锁 VIP。
- **真机验收**：CI 通过不等于真实设备的后台推送、通话、摄像头、媒体和相册保存均已实测。

## 技术栈

- Android：Kotlin、Jetpack Compose、Material 3、AndroidX、WebRTC/LiveKit、Firebase Messaging、WorkManager。
- Backend：Node.js 22、Fastify、TypeScript、JWT、bcryptjs、Zod、WebSocket。
- Data：PostgreSQL 16、Prisma 7、Neon。
- Media：S3 兼容私有对象存储。
- AI：当前服务端实现调用 Agnes API。

## 构建、验证与部署

- Android CI：.github/workflows/android.yml，执行编译、更新策略单元测试和 Lint。
- 正式 APK 发布：.github/workflows/publish-app-update.yml，需要正式签名密钥和匹配的 Firebase Android 配置。
- Backend CI：.github/workflows/backend.yml 与 .github/workflows/backend-push-validation.yml。
- 部署说明：docs/DEPLOYMENT.md。
- 外部服务和配置：docs/EXTERNAL_SERVICES.md。
- API 约定：docs/API_CONTRACT.md。
- 自动设备会话方案：docs/AUTH_SESSION_ARCHITECTURE.md。

**安全提示：**不要将 Render、Neon、Firebase、Agnes、S3、TURN 或发布签名的密钥写入源码、APK、Issue 或聊天记录。