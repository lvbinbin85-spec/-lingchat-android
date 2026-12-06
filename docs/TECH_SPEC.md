# 夏小集技术方案

## 产品定位
夏小集融合成熟即时通讯体验、丰富社交空间与 AI 助手。产品独立建设，不复制微信或 QQ 的商标、专有素材或支付系统。

## Android 客户端
- Kotlin + Jetpack Compose + Material 3。
- 当前实现：五个主要导航页、本机聊天与动态交互、本机账号注册/登录、本机数据持久化。
- 网络接入、Token 安全存储、在线状态、离线消息同步仍待开发。
- 后续本地数据层建议迁移 Room；设置和轻量状态可用 DataStore。

## 服务端（第一阶段已完成并自动验证）
- Node.js 22 + Fastify 5 + TypeScript。
- PostgreSQL 16 + Prisma 6。
- JWT 账号认证，bcryptjs 密码哈希，Zod 请求校验。
- 用户注册/登录、用户搜索、好友申请/接受、会话创建、会话列表、消息历史、REST 文本消息和 WebSocket 实时广播。
- Dockerfile、docker-compose.yml、Render Blueprint 及 Prisma 初始迁移已加入仓库。
- CI 在临时 PostgreSQL 中验证建表、两名用户注册、好友关系、创建会话、消息写入/读取、双客户端 WebSocket 到达和 Docker 镜像构建。

## 服务端架构限制
- 当前 WebSocket 连接表保存在单个 Node 进程内；多实例部署前需 Redis Pub/Sub 或同等分布式事件总线。
- 当前账号标识不代表手机号/邮箱所有权验证；无短信验证码和密码找回。
- 暂未建设媒体对象存储、推送、消息送达/已读状态、撤回、端到端加密、运营后台。
- 后端目前还未部署到公网；Android 客户端仍未连接云端接口。

## AI、通话与支付
- AI 通过统一适配层接入经评估的模型服务。
- 语音/视频通话通过独立 RTC 服务接入。
- 钱包界面与支付交易系统分离；真实资金服务须由具备相应资质的支付合作方提供，并完成地区合规审核。

## 部署与测试
- 部署配置：render.yaml。
- 部署说明：docs/DEPLOYMENT.md。
- 接口约定：docs/API_CONTRACT.md。
- 后端自动测试工作流：.github/workflows/backend.yml。
