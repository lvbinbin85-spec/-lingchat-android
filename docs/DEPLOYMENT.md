# 夏小集部署与当前线上状态

## 当前部署

- API：Render Web Service `xiaxiaoji-api-difc`，Singapore，Free 实例。
- 服务地址：`https://xiaxiaoji-api-difc.onrender.com`。
- 健康检查路径：`/healthz`。
- 数据库：Neon 项目 `xiaxiaoji-db`，主分支位于 AWS Singapore。
- GitHub 仓库：`lvbinbin85-spec/-lingchat-android`，Render 跟踪 `main` 分支并启用自动部署。

**版本说明：** Android 当前代码版本是 `0.8.0`（versionCode 9），不是 `8.0.0`。本次文档更新时，Render 最近一次成功部署仍对应旧的 `0.6.0` 提交；不要据此宣称 0.8.0 后端已经在线。

## 数据库迁移保护

当前仓库包含迁移 `20261207000000_remove_wallet`，其 SQL 会删除 `WalletTransaction` 和 `WalletAccount` 两张表。生产库曾存在钱包账户记录，因此该迁移属于数据破坏性变更。

在获得可验证的生产备份、确认钱包数据保留/归档方案，并在隔离分支验证迁移之前，不得对生产库执行该迁移或触发会自动执行迁移的部署。生产发布前应复核迁移 SQL、Prisma schema 和应用兼容性。

## Render 运行配置

后端至少需要：
- `DATABASE_URL`
- `JWT_SECRET`（至少 32 个字符）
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
