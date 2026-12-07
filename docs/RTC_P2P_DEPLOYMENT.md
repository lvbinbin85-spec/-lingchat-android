# 夏小集 P2P 一对一通话部署

## 当前信令架构

一对一 P2P 信令直接由现有 Render Fastify API 承载，不需要单独部署 Cloudflare Worker、Durable Objects，也不需要把 Cloudflare 和 GitHub 账号绑定。

Android 客户端使用 Render API 的 HTTPS 根地址作为 `RTC_SIGNALING_URL`，通话时将其转换为 WebSocket，并连接 `/ws/<callId>`。服务端只转发 WebRTC Offer、Answer、ICE Candidate、ICE restart 和 hangup 等信令；音视频媒体仍通过 WebRTC DTLS-SRTP 在两端之间传输。

## Render 环境变量

- `RTC_SIGNALING_URL`：例如 `https://<你的 Render API 域名>`。填写 API 根地址，不要附加 `/ws` 或路径。
- `RTC_SIGNALING_JWT_SECRET`：至少 32 个字符的随机高强度密钥，仅保存在 Render 环境变量中；不要写入 APK、GitHub、日志或聊天。

两项都配置后，后端才会向已登录的好友发放短期 P2P 信令票据。票据绑定通话 ID、发起者、接收者及过期时间。WebSocket 端点会校验签名和双方通话成员身份。

## 验证项目

- 两端成功接收 Offer 和 Answer
- ICE Candidate 能双向转发
- ICE restart 请求能转发
- 挂断事件能通知另一端并关闭通话
- 不属于这次通话的用户不能加入信令 WebSocket
- 过期票据、错误签名和错误通话 ID 均被拒绝

仓库的 Backend validation 会自动执行 WebSocket 双端信令冒烟测试。

## 网络与可用性限制

- 当前 ICE 配置使用 STUN，尚未配置 TURN 中继。对称 NAT、企业防火墙和某些移动网络可能阻止直连；这时即使信令成功，媒体也可能无法建立。
- 活动 WebSocket 与短暂待发送信令保存在单个 Render API 进程内；当前服务按单实例运行。实例重启会断开 WebSocket，客户端重新连接后可重新协商，但不等于正式高可用。
- Render 免费实例可能休眠或重启，不应承诺全天候稳定或 100% 接通。
- 应在中国移动、中国联通、中国电信和中国广电网络，以及 Wi-Fi/移动数据切换、锁屏和后台场景下进行真机验收。
