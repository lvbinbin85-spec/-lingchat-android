# 夏小集部署与生产状态

最后核对日期：2026-12-12。

## 当前生产部署

- Render Web Service：xiaxiaoji-api-difc。
- Service ID：srv-dcaj0ee8bjmc73aaemf0。
- URL：https://xiaxiaoji-api-difc.onrender.com。
- Region：Singapore；Plan：Free；当前 1 个实例。
- 部署分支：feature/one-to-one-only，启用 push 自动部署。
- 最近一次已核实的 live deploy commit：eccb309175ed233db24b494f5f9ee4446a8a9a94；生产 server/src/server.ts 与该分支当前文件 blob 一致。
- Neon 项目：xiaxiaoji-db（project royal-mud-77932084），PostgreSQL 16，AWS Singapore，默认分支 main。
- Render Free 服务不提供 SLA；空闲休眠、启动延迟和实例重启可能影响首次请求及长连接。

Render 日志查询接口在本次审计时返回 Loki 503，因此未能完成基于近期日志的零错误确认。不得把“部署状态 live”写成“所有业务已经实机验收”。

## 数据库迁移状态

生产 Neon 的 _prisma_migrations 有 13 条记录；本次审计读取的所有记录均有 finished_at 且 rolled_back_at 为空，最新为 20261211010000_novel_platform。生产 schema 与当前仓库 server/prisma/schema.prisma 对应。

最近核验的主要表数据量（仅供容量观察，非业务 SLA）：User 2、Conversation 1、Message 36、PushDevice 1、RtcCall 53（状态均为 ENDED）、NovelBook 0。不得在公开文档写入用户 ID、消息内容、设备 token 或其他个人数据。

任何破坏性迁移仍须先创建可恢复备份、在独立 Neon 分支测试、验证回滚策略，再按变更审批流程应用到生产库。

## 服务端环境变量

变量名称可通过 Render Dashboard / Render MCP 的只读环境变量列表核对；本文件不包含任何秘密值。

基本运行项：
- DATABASE_URL、DATABASE_URL_UNPOOLED
- JWT_SECRET
- PORT、HOST、NODE_ENV
- NOVEL_ADMIN_TOKEN

按功能配置：
- Firebase：FIREBASE_SERVICE_ACCOUNT_JSON、FIREBASE_ANDROID_PROJECT_ID。
- P2P：RTC_SIGNALING_URL、RTC_SIGNALING_JWT_SECRET，可选 RTC_ICE_SERVERS_JSON。
- Cloudflare TURN/SFU：CLOUDFLARE_TURN_KEY_ID、CLOUDFLARE_TURN_KEY_SECRET，以及 SFU 相关开关/应用凭据和流量监控凭据。
- S3：AWS_ENDPOINT_URL_S3、AWS_ACCESS_KEY_ID、AWS_SECRET_ACCESS_KEY、AWS_REGION、XIA_XIAOJI_STORAGE_BUCKET。
- Agnes：AGNES_API_KEY 及模型/视频开关。

仅检查变量“名称存在”不代表变量值正确；Firebase 配对要由 /healthz 的 pushConfig.projectsMatch 或服务端启动日志确认，第三方服务凭据要通过真实的无敏感信息诊断确认。不要在聊天或 GitHub 写入密钥值。

## Android 发布

- 正式版本：0.9.54 / versionCode 73。
- 正式包名：com.lingchat.app。
- 当前公开 Release tag：xiaxiaoji-v0.9.54-73。
- APK 文件：xiaxiaoji-release.apk；更新清单：xiaxiaoji-update.json。
- 正式发布需有长期签名密钥、有效 Firebase Android 配置、Android 编译/单测/Lint 以及签名校验。
- 自动发布工作流：.github/workflows/publish-app-update.yml；Android 验证：.github/workflows/android.yml。

更新版本时，必须同时增加 versionCode、更新 versionName 和 CHANGELOG.md；不得复用已发布版本码。确认签名证书与上一正式版一致后，再发布更新清单。

## 建议的发布验收清单

1. GitHub Android 验证、Backend 验证全部结束且成功。
2. Prisma schema 与生产迁移一致；在生产操作前另行确认备份可恢复。
3. Render deploy 状态为 live，部署 commit 与计划发布代码相符。
4. 通过健康检查验证 database 和 Firebase 配对状态；如果 endpoint 不可访问，不得记为通过。
5. 测试账号验证注册/登录、好友、REST/WebSocket 消息、已读、媒体上传/下载；推送设备由客户端自动登记，无需人工逐台操作。
6. 自动化验证模拟 100 个独立安装实例并检查所有 Token 的消息/来电扇出；另选不同 Android 版本和厂商的真实设备，检查前台、后台、锁屏、进程终止和系统通知权限。
7. 使用真实主叫端/被叫端设备组合测试摄像头、远端视频解码、EGL/TextureView 渲染、麦克风/扬声器、Wi-Fi/移动网络切换；设备抽样不是产品支持设备数量上限。
8. 验证图片/视频全屏显示、原始比例、旋转方向和 MediaStore 保存。
9. 记录 build run、commit、APK 哈希、签名指纹和真机验收结果。

## 已知限制

- Render Free 单实例可能休眠，不提供高可用 SLA。
- PushDevice 按每个安装的 FCM Token 独立存储，不设固定设备数上限；FCM fan-out 逐个覆盖所有 Token，最多 20 个并发上游请求。
- WebSocket 活动连接和部分通话状态仍有进程内状态，多实例前需共享事件总线和原子状态管理。
- P2P 依赖 ICE/STUN/TURN 实际可达，运营商网络不保证全覆盖。
- 不支持真实钱包/支付；短信/邮箱验证、端到端加密尚未完成。
