# 夏小集 P2P 一对一通话部署

## 当前信令与媒体连接

一对一 P2P 信令由现有 Render Fastify API 的 /ws/{callId} WebSocket 端点承载，不需要单独部署 Cloudflare Worker 或 Durable Objects。音视频优先尝试两台手机之间直连。

Render API 以短期票据绑定通话 ID、拨打者与接听者，只在通话双方之间转发 Offer、Answer、ICE Candidate、ICE restart 和 hangup 等信令。

## ICE / TURN 配置

每次 P2P 呼叫时，后端按以下顺序提供 ICE 服务器：

1. 若设置 RTC_ICE_SERVERS_JSON，使用管理员明确提供的 ICE 配置。
2. 否则，如果 Render 已配置 CLOUDFLARE_TURN_KEY_ID 和 CLOUDFLARE_TURN_KEY_SECRET，且 Cloudflare 月度流量监控最近 10 分钟内健康、尚未触及停止阈值，则按用户生成短期 Cloudflare TURN 凭据。
3. 如果 TURN 凭据不可用或用量安全监控未就绪，则退回 Cloudflare 免费 STUN。该模式在部分 NAT / 防火墙网络上可能无法建立媒体连接。

Cloudflare Realtime TURN 的月度前 1,000 GB 出站流量免费；本项目现有监控安全阈值在 900 GB 停止新中继凭据发放，留出免费额度缓冲。监控异常时 TURN 会关闭并退回 STUN，不会绕过用量安全检查。超过免费额度前应先检查 Cloudflare 账单与用量。TURN 只在直连失败或不可用时作为媒体中继候选，不代表距离本身限制通话。

## 视频显示与诊断

Android P2P 视频使用 LiveKit WebRTC 的 TextureViewRenderer 显示远端与本地摄像头画面，并在收到远端首帧后显示“已显示对方画面”。如果只收到视频轨道但没有首帧，应检查双方摄像头是否开启、相机权限、网络候选线路和视频帧数据。

## 真机验收

需要至少两台真实 Android 手机分别登录两个账号，测试：
- 不同城市、数千公里距离的一对一语音和视频
- 中国移动、中国联通、中国电信、中国广电网络
- Wi-Fi 与移动数据、不同运营商组合、切换网络
- TURN 介入后的视频、音频是否正常；锁屏、后台与来电提醒

自动化 CI 验证后端呼叫接口、重连恢复与双端 P2P WebSocket 信令，但不能替代真实设备与真实运营商网络的音视频验收。

## 当前已知限制

- Render 目前单实例运行。进程重启会断开 WebSocket，客户端可重新连接并重新协商；不等于多实例高可用。
- 即使 TURN 已配置，也不能保证所有受限网络一定放行 UDP/TCP 443/80；某些 VPN、企业网络或区域性网络策略仍可能阻断媒体流。
- 距离数千公里会增加网络往返延迟，但只要媒体路径可用，并不会因为地理距离自动断开。


## 可选 Cloudflare Worker 信令部署

当前 Android P2P 客户端使用后端返回的 `signalingUrl` 和短期票据连接信令端点。默认 Render Fastify `/ws/{callId}` 已可承载该信令；只有明确将 `RTC_SIGNALING_URL` 指向 Cloudflare Worker 的 `/ws/{callId}` 地址时，才需要单独部署 `workers/rtc-signal`。

若启用 Worker：

1. 在 Worker 项目目录执行 `npm install`，然后 `npx wrangler deploy`。
2. 为 Worker 设置 Secret：`npx wrangler secret put RTC_SIGNALING_JWT_SECRET`。
3. 将该值与 Render 后端的 `RTC_SIGNALING_JWT_SECRET` 设置为完全相同的随机强密钥（至少 32 个字符）。不要使用 `APP_JWT_SECRET`，也不要把密钥写入 `wrangler.jsonc`、Git 或 APK。
4. 将 Render 的 `RTC_SIGNALING_URL` 设置为 Worker 的 HTTPS 域名（例如 `https://<worker-domain>`）；客户端会在其后追加 `/ws/{callId}` 并通过 Authorization Bearer 发送短期票据。
5. 访问 Worker 的 `/healthz` 检查服务可用，再用两个真实账号验证票据认证、Offer/Answer、ICE 与 hangup。健康检查成功不代表 WebSocket 信令已验收。

注意：Worker 只转发信令，不承载音视频媒体，也不会替代 Cloudflare Realtime SFU 或 TURN。Worker 的 JWT 验签密钥必须与后端签发票据所用的 `RTC_SIGNALING_JWT_SECRET` 一致。
