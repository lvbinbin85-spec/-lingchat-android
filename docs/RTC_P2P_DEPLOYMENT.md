# 夏小集 P2P 通话信令 Worker

本目录提供独立的 Cloudflare Worker + SQLite Durable Object。它只传输 WebRTC Offer、Answer、ICE Candidate 和挂断事件，不承载或解密音视频媒体。

## 免费计划设计边界

- 使用 SQLite-backed Durable Object，适配 Workers Free。
- Workers Free 和 Durable Objects 有每日请求、CPU、存储/读写额度；超过免费额度时相应操作会失败，不会自动升级。
- WebSocket 使用 Durable Objects Hibernation API；移动网络、系统杀进程或平台维护仍可能断线。
- 当前 Worker 不提供 TURN。只有 STUN 时，部分对称 NAT / 企业网络无法建立 P2P；不能宣传 100% 接通。
- 不保存媒体内容；未送达信令最多缓存 60 秒，最多 32 条，挂断后清理。

## 配置

1. 在 Cloudflare 免费账户中创建 Workers 项目，不选择 Workers Paid。
2. 进入 `workers/rtc-signal` 并运行 `npm install`。
3. 在 Render 后端生成一个独立的随机密钥 `RTC_SIGNALING_JWT_SECRET`（至少 32 个字符）。将完全相同的值以 Worker Secret 设置为 `APP_JWT_SECRET`：

   `npx wrangler secret put APP_JWT_SECRET`

   两处使用同一随机值；不要使用 Render 主 `JWT_SECRET`，也不要将此密钥写进 APK、GitHub 或聊天记录。

   不要把密钥提交到仓库、APK 或聊天。
4. 部署：`npm run deploy`。
5. 健康检查：`https://<worker-name>.<account>.workers.dev/healthz`。
6. 在 Render 后端添加 `RTC_SIGNALING_URL`（Worker HTTPS 根地址）和 `RTC_SIGNALING_JWT_SECRET`（与 Worker Secret 相同的随机值）。后端仅在这两个变量都配置正确时启用 P2P；否则会保留 LiveKit 旧通道或给出未配置提示。

## WebSocket 协议

连接：`wss://.../ws/<callId>`，请求头 `Authorization: Bearer <short-lived-ticket>`。

票据由 Render API 使用现有 JWT_SECRET 签发，声明 `purpose: rtc-signal`、`sub`、`peerId`、`callId` 和 `exp`。

支持消息：`offer`、`answer`、`ice`、`restart`、`hangup`、`ping`。`restart` 由被叫方请求主叫方重新进行 ICE 协商。挂断后 Worker 会记录已结束状态，拒绝旧票据重新连接。

## 安全说明

Worker 验证 HS256 签名、用途、通话 ID、当前用户、对端用户和过期时间。信令只在票据声明的两个参与者之间转发。信令本身不等于媒体加密；WebRTC DTLS-SRTP 负责媒体保护。