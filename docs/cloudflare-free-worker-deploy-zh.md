# 夏小集 Cloudflare 免费通话信令 Worker 部署

本流程只部署已有的 `xiaxiaoji-rtc-signal` Worker，并通过 Wrangler 配置创建 SQLite-backed Durable Object：`CALL_ROOMS` / `CallRoom`。

## 费用与安全前提

1. 在 Cloudflare 账户账单/Workers 计划页面确认当前套餐是 **Workers Free**，不是 Workers Paid。不要升级套餐，不要启用按量付费或自动升级。
2. 配置使用 `new_sqlite_classes`，不创建旧式 KV-backed Durable Object。Workers Free 只支持 SQLite-backed Durable Objects。
3. Workers Free 超出任一免费额度后，该类操作会失败并在每日 UTC 00:00 重置；这意味着超额后通话可能暂时不可用，但不会在 Free 计划内自动按量计费。
4. 部署会更新线上 Worker。此工作流只有手动触发，不会因 push 或合并自动部署；运行时必须同时选择确认免费套餐和 `DEPLOY`。

官方说明：
- Durable Objects 免费计划与超额行为：https://developers.cloudflare.com/durable-objects/platform/pricing/
- Durable Objects SQLite 迁移：https://developers.cloudflare.com/workers/wrangler/configuration/
- Cloudflare GitHub Actions 部署：https://developers.cloudflare.com/workers/ci-cd/external-cicd/github-actions/

## 一次性准备

### 1. 创建范围受限的 Cloudflare API Token

在 Cloudflare Dashboard 的 Account API Tokens 页面创建一个专用 Token：
- 选择 Custom / Edit Cloudflare Workers（用于部署现有 Worker 的权限）。
- 只勾选夏小集所在的 Cloudflare Account，不要扩大到其他账户。
- 不要复用之前的 `XiaXiaoJi-Analytics-Read`；Analytics Read 只能读分析数据，不能部署 Worker。
- Token 创建后只复制一次，不要把它发到聊天里，也不要写进代码文件。

### 2. 在 GitHub 保存两个 Actions Secrets

进入本仓库：
`Settings → Secrets and variables → Actions → New repository secret`

新增：
- Name: `CLOUDFLARE_API_TOKEN`
  Secret: 上一步新创建的 Token
- Name: `CLOUDFLARE_ACCOUNT_ID`
  Secret: Cloudflare 账户 ID

只在 GitHub Secrets 中保存，不要放到仓库文件或聊天消息里。

### 3. 检查 Worker 的现有运行密钥

当前 Worker 代码使用 `APP_JWT_SECRET` 验证通话信令票据。部署前应在 Cloudflare Worker 的 Settings → Variables and Secrets 中确认该 Secret 已存在。不要把它发给任何人；若缺失，需要在 Cloudflare 控制台中自行设置相同的应用共享密钥后再测试。

## 手动部署

合并本 PR 到默认分支 `main` 后：
1. 打开 GitHub 仓库的 Actions。
2. 选择 **Deploy XiaXiaoJi RTC Worker (manual)**。
3. 点击 Run workflow。
4. 只有在已经确认 Cloudflare 账户仍是 Workers Free 时，才将 `confirm_free_plan` 选为 `yes`。
5. 确认准备更新线上 Worker 后，将 `deploy_now` 选为 `DEPLOY`，再运行。

工作流执行 `wrangler deploy`，按仓库中的 `wrangler.jsonc` 声明绑定 `CALL_ROOMS → CallRoom`，并使用 `v1 / new_sqlite_classes` 创建 SQLite namespace。

## 部署后检查

- Cloudflare Worker 的 Bindings 中应能看到 Durable Object：`CALL_ROOMS`，类名 `CallRoom`。
- Worker 仍使用原有名称和 workers.dev 地址。
- `/healthz` 应返回 `status: ok`。
- 最后仍要用两台真实手机测试 1 对 1 建立/接听/拒绝/挂断，包含 Wi-Fi 与移动网络、锁屏和后台场景。

CI 通过不代表 Firebase FCM 真正送达，也不代表跨运营商通话已完成真机验收。
