# 夏小集外部服务与密钥配置

本文以当前 `server/src/server.ts` 的实际实现为准。密钥只放在 Render 环境变量中，不要提交到 GitHub，也不要写入 Android 客户端。

## 当前后端实际接入

- **Render**：托管 Fastify API。
- **Neon PostgreSQL**：账号、好友、会话、消息、动态、收藏及视频任务等数据。
- **S3 兼容对象存储**：聊天媒体和 AI 生成媒体；当前后端通过 AWS SDK 访问配置的 S3 endpoint。
- **Agnes AI**：当前代码中的聊天、图片生成和视频任务供应商。后端请求 Agnes API，不是 Neon AI Gateway，也不是 OpenAI API。

## Render 必需配置

- `DATABASE_URL`：Neon PostgreSQL 连接串，必须保密。
- `JWT_SECRET`：至少 32 个字符的随机密钥。
- `CORS_ORIGIN`：仅在浏览器 Web 客户端跨域访问时配置，填写逗号分隔的精确来源域名；当前 Render 服务未配置此变量。原生 Android 客户端不受浏览器 CORS 限制。

## AI 对话与图片生成（Agnes）

- `AGNES_API_KEY`：Agnes API 密钥。
- `AGNES_BASE_URL`：可选，默认 `https://apihub.agnes-ai.com`。
- `AGNES_CHAT_MODEL`：可选，默认 `agnes-3.0-flash`。
- `AGNES_IMAGE_MODEL`：可选，默认 `agnes-image-2.5-flash`。

后端的聊天接口调用 Agnes Chat Completions；图片接口调用 Agnes Images API，并把生成结果转存到配置的私有对象存储。模型权限、账号额度和供应商价格应在 Agnes 控制台核实。

## AI 视频生成（Agnes，可选且默认关闭）

- `AGNES_VIDEO_ENABLED`：只有明确确认价格、额度和开通状态后，才允许设置为字符串 `true`；默认保持关闭。
- `AGNES_VIDEO_MODEL`：可选，默认 `agnes-video-2.5-flash`。
- 视频生成依赖 `AGNES_API_KEY` 和对象存储配置。创建任务和轮询结果会调用 Agnes 服务，可能产生费用。

不得为了测试而擅自打开视频开关。

## 对象存储（S3 兼容）

- `AWS_ENDPOINT_URL_S3`：S3 兼容服务的 endpoint。
- `AWS_ACCESS_KEY_ID`、`AWS_SECRET_ACCESS_KEY`：存储访问凭据。
- `AWS_REGION`：可选，默认 `ap-southeast-1`。
- `XIA_XIAOJI_STORAGE_BUCKET`：存储桶名称。

当前后端使用 S3 PutObject/GetObject 和预签名下载 URL。存储桶应设为私有，并按最小权限原则发放凭据。

## 其他运行配置

- `PORT`：可选，默认 8080；Render 通常会注入。
- `HOST`：可选，默认 `0.0.0.0`。
- `TENCENTCLOUD_SECRET_ID`、`TENCENTCLOUD_SECRET_KEY`、`TENCENTCLOUD_REGION`：当前源代码未引用，不应仅因旧文档提及就配置或轮换。

## Neon AI Gateway 与 OpenAI

Neon AI Gateway 已在 Neon 项目侧启用，但当前服务端代码没有通过它发送模型请求。当前代码也没有读取 `OPENAI_API_KEY`。因此，现阶段不需要为了现有 AI 功能创建 OpenAI API Key，也不能把“Neon AI Gateway 已启用”描述为“夏小集 AI 已经经由 Gateway 调用”。

若未来决定迁移到 Neon AI Gateway 或 OpenAI，应先实现并测试明确的供应商适配层，再更新密钥、成本控制、错误处理和文档；不得在没有代码调用的情况下宣称已接通。

## 尚未接入的外部能力

- **远程推送**：需要 Firebase/FCM 项目、应用标识匹配和服务端凭据；当前本机通知设置不等于远程推送。FCM 本身免消息费，但送达受 Android 系统后台策略和厂商限制。
- **语音/视频通话**：一对一 P2P 信令直接由现有 Render Fastify API 的 `/ws/<callId>` WebSocket 端点承载，不再依赖 Cloudflare Worker、Durable Objects 或 Cloudflare-GitHub OAuth。Render 需设置 `RTC_SIGNALING_URL`（API 的 HTTPS 根地址，不带 `/ws`）和 `RTC_SIGNALING_JWT_SECRET`（至少 32 位随机密钥；仅保存在 Render 服务端）。后端签发短期 HS256 信令票据，并验证用户、通话 ID、好友双方身份和有效期，只在两位通话成员之间转发 Offer/Answer/ICE。当前 Android WebRTC 仍使用 STUN，尚无 TURN 中继，因此部分对称 NAT、企业网络或运营商网络可能无法直连；后台 FCM 来电仍需 Firebase 项目凭据才能实际送达。通话记录保存在 PostgreSQL，但活动 WebSocket 和短暂待发送信令存在单个 Render 进程内；服务重启会断开连接，客户端可重连并重新协商，但这不是多实例高可用方案。
- **短信/邮箱验证**：需要供应商账号、签名/模板和合规配置；当前账号标识不代表手机号或邮箱已验证。
- **真实支付**：需要合规支付服务商、商户开通、证书和回调验签；当前钱包旧数据与支付能力必须分开处理。未完成前不开放真实资金操作。

## 安全原则

1. 不在聊天、日志、提交记录或客户端中暴露密钥和数据库连接串。
2. 不擅自开启可能收费的模型、视频或存储套餐。
3. 生产迁移前创建并核验可恢复的数据库备份。
4. 对外发布前验证鉴权、访问控制、速率限制、媒体私有权限和错误日志脱敏。
