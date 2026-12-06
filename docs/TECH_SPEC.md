# 夏小集技术方案

## 产品定位
夏小集融合即时通讯、社交空间与 AI 助手，独立建设，不复制其他产品的商标、专有素材或支付系统。

## Android 客户端
- Kotlin + Jetpack Compose + Material 3。
- 当前仓库版本：`0.8.0`（versionCode 9）。
- 具体页面和功能以当前 Android 源码及 API 契约为准；APK 构建成功不等于已完成真机验收或正式签名发布。

## 服务端
- Node.js 22 + Fastify 5 + TypeScript。
- PostgreSQL 16 + Prisma 7。
- JWT 认证、bcryptjs 密码哈希、Zod 请求校验。
- 已实现的后端功能包括账号注册/登录、用户搜索、好友申请与接受、会话、REST 消息、WebSocket 实时广播、消息搜索/已读状态，以及动态、收藏、媒体和 AI 相关接口（以 `docs/API_CONTRACT.md` 和当前实现为准）。
- Dockerfile、Render Blueprint、Prisma 迁移及后端 CI 工作流位于仓库中。

## 当前云端架构
- Render 托管 Fastify API。
- Neon PostgreSQL 保存应用数据。
- S3 兼容私有对象存储保存媒体。
- 当前服务端 AI 代码直接调用 Agnes API：聊天、图片生成及可选视频任务。Neon AI Gateway 虽在项目侧启用，但当前代码没有通过它发送模型请求；当前代码也未使用 `OPENAI_API_KEY`。
- 服务端环境变量与供应商依赖见 `docs/EXTERNAL_SERVICES.md`。

## 发布状态与数据安全
- Android 代码版本为 `0.8.0`，不是 `8.0.0`。
- 本次升级前 Render 仍运行旧版 `0.6.0`；0.8.0 后端正在通过已验证的发布流程部署，最终状态以 Render `live` 部署与线上健康检查为准。
- 生产 Neon 已创建手动快照 `xiaxiaoji-pre-0.8.0-upgrade-backup`，并在独立分支验证后按用户授权删除 `WalletAccount` 与 `WalletTransaction` 两张旧表。当前 `/v1/wallet` 接口已从代码移除，CI 验证其返回 404；这不代表已接入真实支付。
- 部署前必须检查迁移、CI、Render 环境变量；部署后验证健康检查和关键业务流程。

## 架构限制与后续路线
- WebSocket 连接当前保存在单个 Node 进程内；多实例部署前需 Redis Pub/Sub 或等效事件总线。
- 当前账号标识不代表手机号/邮箱所有权验证；短信/邮箱验证、找回流程待完善。
- 远程推送、RTC 音视频通话、端到端加密、真实支付尚需独立接入与安全/合规审核。
- 钱包界面/历史数据与真实支付交易系统必须分离；未接入合规支付服务商前不开放真实资金操作。

## 测试与部署文档
- 部署：`docs/DEPLOYMENT.md`
- 外部服务：`docs/EXTERNAL_SERVICES.md`
- 接口约定：`docs/API_CONTRACT.md`
- 后端 CI：`.github/workflows/backend.yml`
