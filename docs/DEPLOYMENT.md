# 夏小集部署与当前线上状态

## 当前部署

- API：Render Web Service `xiaxiaoji-api-difc`，Singapore，Free 实例。
- 服务地址：`https://xiaxiaoji-api-difc.onrender.com`。
- 健康检查路径：`/healthz`。
- 数据库：Neon 项目 `xiaxiaoji-db`，主分支位于 AWS Singapore。
- GitHub 仓库：`lvbinbin85-spec/-lingchat-android`，Render 跟踪 `main` 分支并启用自动部署。

**版本说明：** Android 当前代码版本是 `0.8.0`（versionCode 9），不是 `8.0.0`。本次文档更新时，Render 最近一次成功部署仍对应旧的 `0.6.0` 提交；不要据此宣称 0.8.0 后端已经在线。

## 数据库迁移保护

当前仓库包含迁移 `20261207000000_remove_wallet`，SQL 为 `DROP TABLE IF EXISTS`，用于删除 `WalletTransaction` 和 `WalletAccount` 两张旧表。

**本次生产变更已执行：** 已先创建手动快照 `xiaxiaoji-pre-0.8.0-upgrade-backup`，并在独立 Neon 分支验证迁移，再按用户授权删除生产库两张旧表。复核时两张表均不存在。生产 `_prisma_migrations` 尚未登记 `20261207000000_remove_wallet`；下一次服务部署会运行 Docker 启动命令中的 `npx prisma migrate deploy`，以幂等 SQL 补记迁移。部署后必须确认 Render 日志无迁移错误，并检查 `_prisma_migrations` 中该迁移已完成。

今后任何新的破坏性迁移，仍须先创建可恢复备份、隔离分支验证和检查应用兼容性。

## Render 运行配置

后端至少需要：
- `DATABASE_URL`
- `JWT_SECRET`（至少 32 个字符）
- `RTC_SIGNALING_URL`（P2P 信令使用的 API HTTPS 根地址）
- `RTC_SIGNALING_JWT_SECRET`（至少 32 个字符的随机信令密钥）
- 视功能而定的 `AGNES_API_KEY`、Agnes 模型配置和 S3 兼容对象存储配置

完整变量名与说明见 `docs/EXTERNAL_SERVICES.md`。密钥值不得写入仓库或聊天记录。视频功能默认关闭，未经费用确认不得开启。

Docker 容器启动时会先执行 `npx prisma migrate deploy`，再启动 Node 服务。因此，触发部署前必须先审查待执行迁移。

## 发布验收步骤

1. 对生产 Neon 分支创建手动快照，并确认快照可用于恢复。
2. 在独立 Neon 分支执行待发布迁移，核对迁移结果和数据结构。
3. 在 GitHub 确认后端 CI、类型检查和 Docker 构建通过。
4. 核对 Render 环境变量名称与功能依赖；不回显密钥值。
5. 确认生产数据迁移方案后再触发 Render 部署。
6. 等待 Render 部署状态为 `live`，检查启动日志无迁移或数据库错误。
7. 请求 `/healthz`，必须返回 `status: ok` 和 `database: connected`。
8. 使用测试账号验证注册/登录、鉴权、好友、双客户端实时消息、消息历史、媒体上传/下载和 AI 功能；不得使用真实用户账号做破坏性测试。
9. 记录部署 commit、迁移结果、回滚点和验收结果。

## 免费实例限制

Render Free 服务可能因空闲而休眠并在请求时唤醒，也可能重启；不应作为高可用或正式商用 SLA 承诺。Neon 和对象存储同样受套餐配额、网络流量和供应商价格影响。上线前应核实当前账户套餐及额度，避免未经批准产生费用。

## 已知架构限制与后续工作

- 当前 WebSocket 连接表保存在单个 Node 进程内；多实例部署前需 Redis Pub/Sub 或同等分布式事件总线。
- 账号注册/登录当前不等于手机号/邮箱所有权验证。
- 远程推送、RTC 通话、端到端加密、真实支付仍需独立设计、接入与安全审核。
- API 契约见 `docs/API_CONTRACT.md`；技术概览见 `docs/TECH_SPEC.md`。
