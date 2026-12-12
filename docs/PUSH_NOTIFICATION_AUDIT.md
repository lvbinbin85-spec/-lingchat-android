# 夏小集推送链路审计

最后核对：2026-12-12。

## 当前实现

- Android 工程包含 Firebase Google Services 配置；项目 ID 为 xxji-c710e，包名 com.lingchat.app。
- Server 通过 Firebase Admin HTTP v1（服务账号 JWT/OAuth）向用户在 PushDevice 表中登记的设备 token 发送数据消息。
- Android 的 PushNotifications 实现 token 获取、有限重试、设备注册/注销/核验、通知渠道和 token 轮换后的重新登记。
- 消息推送会尊重账号设置中的新消息通知开关，并在应用处于前台且当前会话正在打开时抑制系统通知。
- 来电 FCM 只是唤醒提示；客户端收到后会请求认证的 /v1/calls/incoming API 核实 callId 和 conversationId，再显示来电提醒。
- 由于 FCM 的后台投递受 Android 通知权限、厂商后台策略、Google Play 服务和网络影响，服务端接受消息不等于用户屏幕一定显示。

## 生产观察

Neon 生产库在本次审计读取时只有 1 个 ANDROID PushDevice token。生产库有 2 个用户，但这两个计数不能证明第二台手机一定缺少登记，因为设备 token 与账号不是一一对应关系；若一台设备切换账号，同一个 token 会被关联到当前账号。

**要求：**每台要接收推送的实体手机必须分别登录目标账号，并在设置页执行“重新登记本机推送设备”，直到显示“当前手机已登记”。然后在另一台设备发送消息/呼叫，测试本机前台、后台、锁屏和进程终止状态。

## 安全存储修复（当前分支）

- 当前分支把会话访问令牌和会话资料保存在 Android Keystore AES-GCM 加密的 SharedPreferences 记录中。
- FCM token 刷新、设备登记 stale-session 检查、通知偏好和来电验证必须使用相同 Keystore 解密入口；不得再从旧的明文 cloud_access_token、cloud_user_id 键读取。
- 首次启动会从旧版明文偏好迁移到加密记录并删除旧键；若 Keystore 解密失败则 fail closed，需要重新登录。
- 应用设置 allowBackup=false，避免把应用私有数据备份到其他设备后出现原设备 Keystore key 缺失。

上述会话加密已随 0.9.54 正式 APK 发布。仍需在 0.9.53 已登录设备升级后，核验无需重新登录、FCM token 自动登记、后台消息/来电及退出登录清理；未完成真机测试前不宣称推送链路全部验收。

## 关键故障定位

1. 设置页“服务器核验”显示当前手机未登记：检查 FCM token 获取、系统 Google Play 服务、网络、Firebase Android project 和服务端 service account project 是否匹配。
2. token 获取失败 SERVICE_NOT_AVAILABLE：Android 有限退避重试；若持续失败，检查网络、日期时间、Google Play 服务和 Firebase 项目状态。
3. Server healthz 的 pushConfig.projectsMatch 必须为 true 才能证明 Firebase server account 与 Android project 配对。
4. 服务端登记设备数量只代表 token 行数；要判断某台设备，必须发送 token 核验请求。
5. Android 系统通知关闭或 Android 13+ 没有 POST_NOTIFICATIONS 授权时，推送可能收到但不显示。
