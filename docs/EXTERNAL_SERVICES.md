# 夏小集外部服务与运行配置

最后核对：2026-12-12。本文只记录源码和服务配置的结构事实，不记录任何秘密值。

## 当前使用的服务

- Render：Fastify API 托管，Singapore Free 单实例。
- Neon PostgreSQL：账号、好友、消息、会话、动态、收藏、通话记录和小说进度。
- S3 兼容对象存储：聊天与 AI 媒体私有存储；服务端用 AWS SDK 访问。
- Firebase Cloud Messaging：Android 设备 token 注册、消息与来电推送代码已实现；Android 客户端工程包含 Google Services 配置。
- Agnes AI：当前服务端 AI Chat、图片生成和可选视频任务供应商。
- Cloudflare TURN：服务端有按用户生成短期 ICE/TURN 凭据的实现，并由数据库 egress 监控门控。
- Cloudflare Realtime/SFU：代码已实现可选路径，但需独立开关、应用凭据与费用/使用量监控确认。

## Render 必需配置

- DATABASE_URL：Neon 连接串。
- JWT_SECRET：至少 32 个字符随机密钥。
- PORT、HOST：可选，默认由应用代码决定。
- CORS_ORIGIN：浏览器 Web 客户端跨域时才配置精确来源；Android 原生 HTTP 客户端不受浏览器 CORS 限制。

完整密钥只保存在 Render Environment 中。只读审计可列出环境变量名称，但不应在代码、日志或聊天内容中回显值。

## Firebase / FCM

Android 客户端 app/google-services.json 核对到：
- Firebase project ID：xxji-c710e。
- Android package：com.lingchat.app。
- Firebase Android App ID：1:562324370208:android:e9bdde894c0c15d0a2dd45。

Render 服务的服务端配置项名称包括：
- FIREBASE_SERVICE_ACCOUNT_JSON
- FIREBASE_ANDROID_PROJECT_ID

后端会在 /healthz 与启动日志中报告服务端 Firebase 账号是否配置、Android project 是否配置及二者是否匹配。当前审计确认变量名存在、Android 配置包名与 app package 匹配；由于无法从本次会话成功读取线上 /healthz，不能把运行时 projectsMatch 标记为已验收。

FCM 能否真正送达还取决于每台设备的 Firebase token 是否成功登记、系统通知权限、系统后台限制和 Google Play 服务状态。每台设备必须分别登录并登记；一台设备登记成功不代表其他设备已登记。

## P2P 通话与 Cloudflare TURN

服务端变量名包括：
- RTC_SIGNALING_URL
- RTC_SIGNALING_JWT_SECRET
- 可选 RTC_ICE_SERVERS_JSON

若没有自定义 ICE JSON，服务端默认使用 Cloudflare STUN。若同时配置 CLOUDFLARE_TURN_KEY_ID 和 CLOUDFLARE_TURN_KEY_SECRET，服务端可以申请短期 TURN 凭证；但必须先确认数据库中的 cloudflare_usage_guard 监控记录：
- monitor_ok = true
- blocked = false
- last_checked_at 距当前时间不超过 10 分钟。

审计读取时（2026-12-11 20:03:43 UTC），本月监控记录为健康且未阻断。代码每 5 分钟轮询 Cloudflare Analytics；监控不健康/过期则 fail closed 并回退 STUN。代码阈值默认约为 700 GB warning、800 GB restrict、900 GB stop、950 GB emergency；应用端保护不是供应商账单硬上限，Cloudflare 实际计量仍是最终权威。

Cloudflare SFU 路径需同时满足 CLOUDFLARE_REALTIME_ENABLED=true、CLOUDFLARE_SFU_USAGE_MONITOR_CONFIRMED=true、CLOUDFLARE_REALTIME_APP_ID 和 CLOUDFLARE_REALTIME_APP_SECRET。变量名存在不等于开关实际启用；需要读不含秘密的健康状态或发起测试会话核验。

## Agnes AI

- AGNES_API_KEY。
- AGNES_BASE_URL（默认 https://apihub.agnes-ai.com）。
- AGNES_CHAT_MODEL、AGNES_IMAGE_MODEL。
- AGNES_VIDEO_ENABLED、AGNES_VIDEO_MODEL。

当前代码直接访问 Agnes API。AI 视频生成可能消耗额度或产生费用，必须以供应商账户实际授权和价格为准；不要为了诊断擅自开启收费任务。

## S3 兼容对象存储

- AWS_ENDPOINT_URL_S3
- AWS_ACCESS_KEY_ID
- AWS_SECRET_ACCESS_KEY
- AWS_REGION
- XIA_XIAOJI_STORAGE_BUCKET

桶应设为私有，凭据遵循最小权限原则。上传票据有时效并绑定用户、对象 key 和内容长度；客户端下载仍须鉴权。

## 未接入或未完成

- SMS/email OTP、手机号/邮箱所有权验证。
- 真实支付/钱包、转账和收款。
- 端到端加密。
- 没有取得授权的第三方小说全库 API/正文。
- Cloudflare SFU/TURN 是否可用须按上述运行时门控核验；不能只看变量名。
- 当前代码未通过 Neon AI Gateway 或 OpenAI API 发模型请求。Neon AI Gateway 在 Neon 项目侧启用，不代表 app 的请求已经路由到 Gateway。

## 密钥安全

1. 不在 Android APK 内放服务端凭据。
2. 不在聊天、GitHub 源码、Issue 或日志中暴露连接串和私钥。
3. 只有在明确授权且先检查当前环境变量名称后才可更改运行配置。
4. 生产数据库迁移前，先有可恢复备份并独立分支验证。
