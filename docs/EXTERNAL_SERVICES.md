# 夏小集外部服务接入清单

本文件记录真实支付、推送、通话和生成式媒体服务的接入要求。密钥只应放在 Render 环境变量或相应服务的密钥管理功能中，不要提交到 GitHub，也不要直接写进 Android 客户端。

## 已接入的基础设施

- Neon PostgreSQL：用户、好友、会话、消息、动态、收藏、钱包账本和视频生成任务。
- Neon 私有对象存储：聊天附件、AI 图片和生成视频的长期保存。
- Neon AI Gateway：AI 问答、总结、翻译、智能回复；AI 图片生成使用 Responses API 图像工具。
- Render：托管后端 API。

## AI 问答与生图（CloudBase 内置模型）

后端优先使用 CloudBase 内置模型，避免默认消耗独立 Neon AI Gateway 额度。需要在 Render 配置：

- `CLOUDBASE_ENV_ID`：用户的 CloudBase 环境 ID
- `TENCENTCLOUD_SECRET_ID`
- `TENCENTCLOUD_SECRET_KEY`
- `XIA_XIAOJI_AI_PROVIDER=cloudbase`
- 可选 `CLOUDBASE_TEXT_MODEL=hy4`（默认 `hy4`）

还需在 CloudBase 控制台启用 `cloudbase` 模型分组中的目标文本模型，以及 `hy-image-v3.5-preview` 生图模型。后端每次调用前会核对模型是否已启用，不会擅自替用户开启模型。图片生成返回的临时 URL 会立即转存到 Neon 私有对象存储。

CloudBase 免费体验环境的资源点额度有限；资源点耗尽或环境到期时服务会受限。不要开启超限按量计费，先使用体验额度并观察实际消耗。

## AI 视频生成（腾讯云媒体处理 MPS，可选付费服务）

后端已实现腾讯云 MPS 混元 1.5 任务提交、状态轮询和结果转存，但 MPS 是独立视频服务，不应假定 CloudBase 的 3000 资源点可以抵扣它。

默认保持关闭。只有在明确确认账户已开通 MPS、了解计费并同意启用后，才可在 Render 设置：

- `TENCENTCLOUD_SECRET_ID`
- `TENCENTCLOUD_SECRET_KEY`
- `TENCENTCLOUD_REGION`（可选，默认 `ap-guangzhou`）
- `XIA_XIAOJI_ALLOW_PAID_VIDEO=true`（必须明确启用）

未设置最后一个开关时，服务端会拒绝创建视频任务，不会产生视频调用费用。
## 支付与钱包

钱包余额和账单读取、数据库账本已经建立。真实充值、提现、转账、红包、银行卡绑定还需要：

- 微信支付或支付宝商户账号及应用/商户 ID
- 商户 API 证书、私钥和回调配置
- 对应支付产品开通及合规审核

未完成这些步骤前，不会开放真实资金操作，也不会生成虚假的交易记录。

## 消息推送

需要 Firebase 项目、Android 应用包名匹配、Firebase 配置文件，以及服务端 FCM 凭据。当前应用内通知设置是本机设置，不等于远程推送。

## 语音与视频通话

需要接入实时音视频（RTC）供应商，例如腾讯云 TRTC 或 Agora，并配置 App ID、服务端密钥、短期用户 Token 签发和必要的 TURN/网络穿透服务。未配置前不显示“已接通”的假通话。

## 手机号短信验证

需要短信服务商账号、签名、模板和发送资质；中国大陆短信还需要符合当地实名与签名模板审核要求。当前登录不应被描述为已完成短信验证码验证。

## Neon AI Gateway 额度

Neon AI Gateway 的 API 凭据已保存到 Render。模型可用性和实际调用仍取决于 Neon 项目是否开通对应模型并有可用 AI credits。
