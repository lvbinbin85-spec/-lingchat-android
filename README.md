# 夏小集（Xia Xiao Ji）

夏小集是 Android 社交通讯应用，定位为即时通讯、社交空间与 AI 助手融合。品牌口号：**不求满世界相识，只愿一颗真心相知。**

## 当前发布状态

- 当前公开 Android 正式版：**0.9.56（versionCode 75）**。
- 包名：com.lingchat.app；最低系统版本以 app/build.gradle.kts 为准。
- 正式 APK 和更新清单通过 GitHub Release 发布；正式发布流水线会校验 APK 签名、SHA-256、包名、版本码及 Firebase Android 配置。
- Android 源码当前工作分支：feature/one-to-one-only。
- 生产 API：Render 服务 xiaxiaoji-api-difc，地址 https://xiaxiaoji-api-difc.onrender.com。
- 数据库：Neon PostgreSQL 项目 xiaxiaoji-db，AWS Singapore 区域。
- 最近一次已核实的 Render 部署为 eccb309175ed233db24b494f5f9ee4446a8a9a94；其后端 server/src/server.ts 与当前分支相同。Render 当前为 Free 单实例，不提供高可用承诺。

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

## 明确尚未完成或有限制的能力

- **账号验证**：注册支持账号标识和密码，但目前没有短信验证码、邮箱验证码或手机号/邮箱所有权验证；账号标识不能视为已核验身份。
- **端到端加密**：目前没有端到端加密协议；服务端为实现消息同步而处理消息内容。不要把普通 TLS/数据库安全称为端到端加密。
- **支付/钱包**：真实钱包、转账、收付款和支付渠道未接入；旧钱包表已按迁移移除。
- **群组通话/屏幕共享**：产品页面中部分入口仍为占位或未接入完整服务；当前通话开发范围是好友之间的一对一语音/视频通话。
- **跨网通话**：P2P 可使用 STUN；Cloudflare TURN 依赖运行时密钥和最近一次健康的流量监控，监控不健康时会安全回退到 STUN。受限网络仍可能无法直连。不能只凭 APK 编译通过宣称所有运营商网络可用。
- **推送送达**：每个安装实例首次使用时仍须完成账号身份验证，之后恢复本机保存的会话并自动登记 FCM Token；Android 13 及以上仍需用户授予系统通知权限。生产数据库的设备记录数是某一时点的观测，不是设备数量上限。
- **多设备规模**：数据库没有每账号两台或十台的设备数限制；推送会遍历全部有效 Token，并以有界并发发送。当前 Render Free 单实例仍不保证 1000 台设备同时在线的容量或 SLA；多实例扩容前需把 WebSocket 广播和通话活动状态迁至共享基础设施。
- **小说版权**：数据库没有可公开展示的授权书目；不抓取、不破解、不解锁 VIP。七猫中文网免费网页与七猫免费小说 App 不是同一书库。
- **运营可靠性**：Render Free 单实例可能冷启动/重启；当前 WebSocket 连接和部分通话活动状态包含进程内状态，不是多实例高可用架构。
- **真机验收**：编译、单元测试、Lint 和签名成功不等于完成真实设备的摄像头/麦克风、后台推送、相册保存或各运营商实测。自动化推送测试模拟 100 个独立安装实例，但不替代真实硬件与网络测试。

## 技术栈

- Android：Kotlin、Jetpack Compose、Material 3、AndroidX、WebRTC/LiveKit、Firebase Messaging。
- Backend：Node.js 22、Fastify、TypeScript、JWT、bcryptjs、Zod、WebSocket。
- Data：PostgreSQL 16、Prisma 7、Neon。
- Media：S3 兼容私有对象存储。
- AI：当前服务端实现调用 Agnes API；Neon AI Gateway 已在项目侧启用，但当前代码不通过它发送模型请求。

## 构建、验证与部署

- Android CI：.github/workflows/android.yml，执行编译、更新策略单元测试和 Lint；条件满足时执行发布/运行时检查。
- 正式 APK 发布：.github/workflows/publish-app-update.yml，需要正式签名密钥和匹配的 Firebase Android 配置。
- Backend CI：.github/workflows/backend.yml 与 .github/workflows/backend-push-validation.yml。
- 部署说明：docs/DEPLOYMENT.md。
- 外部服务和配置：docs/EXTERNAL_SERVICES.md。
- API 约定：docs/API_CONTRACT.md。
- 本轮全项目质量审计：docs/QUALITY_AUDIT_2026-12.md。

**安全提示：**不要将 Render、Neon、Firebase、Agnes、S3、TURN 或发布签名的密钥写入源码、APK、Issue 或聊天记录。