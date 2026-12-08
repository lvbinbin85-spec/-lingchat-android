# 夏小集 Cloudflare Realtime SFU 改造方案（实施前技术设计）

## 当前代码事实（main 分支核查）

- Android 使用 `io.livekit:livekit-android:2.28.0` 和 LiveKit Compose 组件。
- `MainActivity.kt` 的 `LiveCallScreen` 使用后端返回的 `roomUrl`、`token` 连接 LiveKit。
- `server/src/server.ts` 的 `/v1/calls`、`/v1/calls/:callId/accept` 依赖 `LIVEKIT_URL`、`LIVEKIT_API_KEY`、`LIVEKIT_API_SECRET`，并使用 `livekit-server-sdk` 生成令牌。
- `workers/rtc-signal/src/index.js` 当前实现 WebSocket 信令房间，支持 offer、answer、ICE、restart、hangup、ping；它没有调用 Cloudflare Realtime SFU Connection API，也不承载音视频媒体。
- 因此目前 Worker 部署成功不能使现有 LiveKit 通话自动工作。

## 目标

第一阶段仅实现好友之间一对一语音/视频通话。每个用户可独立发起或接听好友通话。保留现有身份验证、好友/会话权限、来电事件与 Android 来电 UI；媒体平面切换到 Cloudflare Realtime SFU。未来多人扩展不纳入本阶段。

## Cloudflare SFU 接口流程（服务端持有密钥）

官方 API 基址：`https://rtc.live.cloudflare.com/v1`。SFU App Secret 只能保存在可信后端环境变量，绝不能下发 Android 或 Worker 客户端。

1. 后端验证 JWT、会话成员关系、好友屏蔽状态及通话忙线状态。
2. 为通话双方分别创建 SFU session：`POST /apps/{appId}/sessions/new`。
3. Android 原生 WebRTC PeerConnection 创建音视频 offer；后端按 Cloudflare 的 tracks/new 协议创建本地发布轨道并完成 SDP 协商。
4. 后端通过应用信令把发布者 session ID 和 trackName 授权给另一方。
5. 接听方建立接收 session，使用 tracks/new 订阅对方音视频轨道，并完成 SFU offer/answer 与 renegotiate。
6. 任一方挂断时，双方停止本地轨道，后端关闭 SFU tracks/session，并通过推送/信令通知对方。
7. 所有会话和轨道创建、订阅、关闭请求必须检查 HTTP 状态、顶层错误及每个 track 结果；同一 session 的 SDP renegotiation 必须串行。

## Android 端改造

- 引入经过确认的 Android WebRTC 原生库（需确认 Maven 坐标、ABI、许可、维护状态和 Android 14/15/16 兼容性后再选定）。
- 新建独立 RTC 层，封装 PeerConnectionFactory、音频/摄像头采集、offer/answer、ICE、track 回调、连接状态、重连和资源释放。
- 将 LiveKit Compose 的视频渲染替换为原生 WebRTC 视频轨道渲染；保留现有通话页面交互。
- 音频路由需覆盖听筒、扬声器、蓝牙耳机；处理摄像头切换、静音、前后台和权限撤销。
- 信令消息必须做 callId、双方 userId、消息类型、大小、速率与时效校验；不得信任客户端提供的任意 SFU session/track ID。

## Worker 与后端边界

- 后端是唯一持有 SFU App Secret 的可信组件，负责 SFU API 调用及授权。
- Worker 只负责经过 JWT 鉴权的信令中继，不接收或转发音视频媒体。
- 扩展 Worker 消息类型前，必须验证发送者/接收者确实属于该 callId，并为每个通话设置 TTL、最大消息体、速率限制及清理机制。
- 当前后端 activeRtcCalls 使用进程内 Map；在 Render 重启或多实例时状态会丢失。正式接入前需将通话状态迁移到持久化/共享状态存储，或证明部署严格单实例并处理重启恢复。

## 免费额度与费用保护（上线门槛）

Cloudflare Realtime 官方价格说明：SFU 与 TURN 合计每月前 1,000 GB 出站免费，之后按每 GB 0.05 美元计费；Worker、Durable Objects 等资源另计费。不能把免费额度理解为超限自动停止。

- 在没有可验证、可靠且有安全余量的用量监测与硬停止方案前，不创建生产 SFU App、不配置付费资源、不启用自动升级。
- 不能只用客户端统计或 SFU 单次 API 返回的 bytesProcessed 当作最终计费值。
- 上线前必须确认 Cloudflare 是否提供可查询的权威账单/用量接口及更新延迟；如果无法保证在超额前停用新会话并关闭现有会话，就必须保持该方案关闭。
- 需要在账户侧确认 Workers/Realtime 计费设置与付款方式状态；不要求用户在聊天中发送任何密钥或付款资料。

## 网络与可靠性限制

- WebRTC ICE 需要 STUN；遇到受限 NAT/防火墙时需要 TURN。仅有 Worker 信令不能替代 TURN 或 SFU。
- Cloudflare 官方说明 Realtime TURN 不运行在 Cloudflare 中国网络内。中国移动、联通、电信、广电的可达性、丢包、时延必须分别在真实网络实测，不能作全网必通承诺。
- 直连/中继策略必须有超时、连接失败提示、ICE restart 和重建 session 的恢复路径。

## 验收门槛（全部通过才考虑 APK）

1. 后端单元/集成测试：未授权用户、非会话成员、屏蔽关系、忙线、过期通话、SFU API 部分失败均被正确拒绝和清理。
2. Worker 测试：无效/过期 JWT、伪造 callId、错误 peerId、超大消息、速率超限、重复挂断、房间过期。
3. Android 编译与自动化测试通过，且不再通过 LiveKit SDK 发起媒体连接。
4. 两台真实 Android 手机分别测试语音和视频、接听/拒绝/挂断、锁屏来电、后台唤醒、Wi-Fi 与蜂窝网络切换、弱网重连。
5. 分别在中国移动、联通、电信、广电网络实测；未实测的网络必须明确标为未验证。
6. 费用保护经过可重复测试；无法证明超额前硬停止则不得开放 SFU 生产调用。

## 参考官方文档

- Realtime SFU 概览：https://developers.cloudflare.com/realtime/sfu/
- Connection API：https://developers.cloudflare.com/realtime/sfu/api/
- Sessions and tracks：https://developers.cloudflare.com/realtime/sfu/concepts/sessions-tracks/
- Connection patterns：https://developers.cloudflare.com/realtime/sfu/get-started/connection-patterns/
- Pricing：https://developers.cloudflare.com/realtime/sfu/platform/pricing/
- TURN：https://developers.cloudflare.com/realtime/turn/

