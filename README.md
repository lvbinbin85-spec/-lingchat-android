# 夏小集（Xia Xiao Ji）

夏小集是一款面向 Android 的社交通讯应用，方向为成熟即时通讯体验、丰富社交空间与 AI 助手融合。

## 当前工程状态

- Android 原生客户端：Kotlin + Jetpack Compose + Material 3。
- 本机交互版：会话、文字聊天、朋友圈发布/点赞/评论、本机账号注册登录和本机数据保存。
- 独立云端服务：Node.js 22 + Fastify + PostgreSQL + Prisma + JWT + WebSocket。
- 服务端已通过 GitHub Actions 的 PostgreSQL 数据库迁移、双用户注册、好友申请、会话创建、REST 消息收发、WebSocket 双客户端实时投递和 Docker 镜像构建测试。
- Render Blueprint 已放入仓库，但服务尚未部署到公网；Android 客户端也尚未接入线上 API。

## 产品目标

- 通讯：账号、好友、单聊、群聊、文字/图片/语音/文件消息、通知。
- 社交：动态/空间、兴趣内容、个人主页与个性化。
- AI：独立 AI 助手及聊天辅助能力。
- 服务：钱包、收付款等真实资金能力须由合规支付合作方提供，并完成地区审核。
- 通话：语音/视频能力通过合规 RTC 服务接入。

## 构建与部署

- Android APK：向 main 分支提交代码后，GitHub Actions 自动构建 Debug APK。
- Backend CI：检查 Prisma schema、生成客户端、TypeScript 编译、PostgreSQL 迁移、REST/WebSocket 冒烟测试和 Docker 构建。
- 部署步骤见 docs/DEPLOYMENT.md；API 接口约定见 docs/API_CONTRACT.md。

## 真实性说明

当前 Android 登录仍是本机体验账号，手机之间尚未通过公网服务互通。后端代码已在 CI 临时数据库中测试通过，但尚未托管上线。手机号短信验证、邮箱验证、AI 模型、推送、媒体存储、语音视频、支付及正式商用安全审计仍未完成。
