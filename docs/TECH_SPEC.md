# 灵聊技术方案（第一版）

## 客户端
- Android：Kotlin + Jetpack Compose + Material 3
- 架构方向：MVVM / Clean Architecture
- 网络：Retrofit + OkHttp（后续接入）
- 本地：Room + DataStore（后续接入）
- 实时消息：WebSocket（后续接入）

## 服务端方向
采用模块化单体起步，逐步拆分用户、好友、会话、消息、动态、通知、AI 网关和运营管理模块。
建议基础设施：PostgreSQL、Redis、对象存储、日志与监控。

## AI 与通话
通过统一适配层接入国内与国际模型；语音/视频通话通过独立 RTC 服务接入。

## 当前范围
本仓库目前是可持续扩展的 Android 客户端起步工程。登录、真实消息、服务端、AI 服务、推送、RTC、支付和审核均未接入。
