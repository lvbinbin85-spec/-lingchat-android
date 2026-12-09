# 夏小集跨品牌推送兼容方案

## 目标与边界

目标是让好友数量增长时不需要逐个好友人工登记设备。每个用户只在自己的每台设备首次登录/安装后，由客户端自动获取该设备平台的推送令牌并登记；服务端按用户查询其全部有效设备并逐台投递。设备数与好友数不是同一个限制维度。

不能承诺“市面所有手机 100% 永远即时送达”。推送送达还受系统权限、省电策略、厂商后台限制、网络、用户强制停止应用、服务商配额和平台政策影响。用户关闭通知或强制停止应用时，应用不能绕过系统保证送达。

## 当前代码基线（2026-12-09）

- 当前 Android 工程为 Kotlin 原生应用。
- Android 依赖 Firebase Messaging；客户端获取 FCM token 并向 `POST /v1/push/devices` 登记。
- 服务端 `PushDevice` 以 token 唯一、按 userId 建索引，可为一个账号保存多台设备。
- 原始基线仅发送 FCM；阶段 A 的后端适配已先行加入：登记接口可接受 `VIVO` provider，消息与来电按 `FCM` / `VIVO` token 分流，并有受登录保护的 `/v1/push/providers` 配置状态接口。
- Android 客户端已加入 vivo/iQOO 设备识别、明确同意后才初始化的设置开关、反射式 PushClient 桥接、RegId 登记和 FCM 回退；但官方 SDK JAR 尚未加入，尚未取得实际 AppID/AppKey/AppSecret，也未完成 RegId 变化回调和点击路由的最终 SDK 版本适配。没有官方 SDK 和凭据时会退回 FCM，不会误报为 vivo 已启用。
- 仓库目前没有 iOS 工程；没有 APNs token 注册、APNs provider 或 iOS 客户端。
- Render 环境变量名审计中未见 vivo/Huawei/Xiaomi/OPPO/APNs 凭据配置。不得把密钥提交到仓库。

## 目标架构

### 客户端设备注册

客户端按实际可用能力自动选择推送 provider，而不是要求用户选择品牌：

1. Google Play 服务可用：FCM。
2. vivo / iQOO 设备：集成 vivo Push SDK，取得 vivo push token。
3. Huawei/Honor 设备：按实际系统及服务可用性集成 Huawei Push Kit；Honor 设备需单独验证其当前 HMS/系统能力，不能只凭品牌名假定。
4. Xiaomi / Redmi / POCO：集成 Mi Push。
5. OPPO / OnePlus / realme：按各自 SDK、系统版本和开发者平台政策接入 OPPO Push；不同子品牌需真机验证。
6. 其他 Android 设备：优先 FCM；若没有 GMS 且没有可用 OEM provider，显示“当前设备后台推送能力未完成配置”，保留应用内 WebSocket/前台通知，不谎称后台可达。
7. Apple iPhone：必须有 iOS 客户端，通过 APNs 注册 device token；FCM for iOS 也最终依赖 APNs 配置，不能用 Android FCM token 替代。

每个设备可以拥有一个或多个有效 provider token。令牌刷新、退出登录、卸载/失效反馈均需自动更新或删除。token 只在 TLS 传输并由服务端存储，不显示给用户。

### 服务端发送

- 抽象统一 PushProvider 接口，输入目标设备和标准化消息事件。
- 以设备 provider/platform 分流到 FCM、vivo、Huawei、Mi、OPPO、APNs sender。
- 每台设备独立处理成功、可重试失败、永久失效；永久失效令牌删除。
- 同一设备如果有多个可用通道，应制定主备或去重策略，避免同一来电/消息重复弹出。
- 消息通知与来电通知使用不同 TTL/优先级；来电需短 TTL，消息可按产品策略保留。
- 只发送通知唤醒/事件标识；客户端再向鉴权 API 拉取消息/来电详情，避免敏感正文直接进入厂商推送载荷。
- 对 provider 错误码、重试、限流和发送结果做脱敏日志与监控。

## 实施顺序

### 阶段 A：vivo / iQOO + 现有 FCM

- 已完成：服务端增加 vivo 鉴权缓存、单设备消息发送、来电发送、无效 RegId 清理、配置状态接口；原有 ANDROID/FCM 令牌仍保留发送路径。Android 设置页也已加入设备识别、vivo SDK 隐私同意提示和 FCM 回退。
- 待完成：从 vivo 开放平台下载当前官方 Android SDK（JAR），放入 `app/libs`；补充开放平台的 AppID/AppKey，服务器端配置 AppSecret；再按该 SDK 的真实接口完善 RegId 刷新接收器/通知点击行为，并在 iQOO 真机验收。
- Render 需配置 `VIVO_PUSH_APP_ID`、`VIVO_PUSH_APP_KEY`、`VIVO_PUSH_APP_SECRET`；服务端 sender 已按这三个变量读取，AppSecret 不得放在客户端或 Git。
- `VIVO_PUSH_TEST_MODE` 默认开启：未正式上架时使用 `pushMode=1`，仅向 vivo 后台登记的测试 RegId 发测试推送；只有通过正式上架/推送审核并验证系统消息分类后，才可显式关闭测试模式。
- Android 设置页可复制本机 vivo RegId，供管理员添加到 vivo 推送运营平台的测试设备列表。
- 在 vivo 开发者平台创建应用并取得 appId/appKey/appSecret 等必要凭据；未提供前不能完成真实发送验收。

### 阶段 B：其他 Android 厂商

- 按 Huawei、Xiaomi、OPPO 等厂商分别接入官方 SDK 与服务端 sender。
- 对 Honor、OnePlus、realme、Redmi、POCO 等子品牌/系统版本逐台核验 SDK 可用性，不能只按品牌字符串推断。
- 对无 GMS、无 OEM 推送服务的设备明确提示能力边界。

### 阶段 C：iOS / APNs

- 新建独立 iOS 客户端工程（登录、设备注册、通知权限、通知点击路由、来电处理）。
- Apple Developer 账号创建 App ID、Push Notifications capability、APNs authentication key 或证书。
- 后端新增 APNs provider，使用服务端安全凭据；不得把 APNs 私钥放在客户端或 Git。
- 通过真实 iPhone 测试前台、后台、锁屏、通知点击、来电取消/过期等场景。

## 验收矩阵

每个厂商至少测试真实设备的：首次登录自动登记、令牌刷新、登出注销、前台、后台、锁屏、重启、应用进程被回收、网络切换、通知权限关闭、系统省电限制、强制停止、重复消息去重、来电短 TTL、服务端失效令牌清理。

建议首批设备：用户的 iQOO（vivo 系）Android 手机和 iPhone。之后逐步扩展到华为、小米、OPPO、荣耀、OnePlus、realme、Redmi、POCO 及其他 Android 设备。

## 费用和隐私约束

- 不擅自开通收费推送产品或付费短信。
- 每家厂商的免费/收费政策、配额和开发者资格须在其官方控制台核实；不得假定全部永久免费。
- 所有密钥仅放 Render secrets；不放 Android APK、iOS App 或 Git 仓库。
- 只登记当前登录用户自己的设备，不需要用户逐个好友操作；设备令牌不能被其他用户读取。
- 推送服务接受成功不等于手机已显示通知，必须做真机端到端验收。


## vivo 测试与正式推送限制

- vivo 开发者平台应用包名必须与 Android `applicationId` 一致，本项目包名为 `com.lingchat.app`。
- 公开的 2026-10-21 接入指引指出，未上架 vivo 应用商店的应用只能向已配置的测试设备发送测试消息；正式消息推送需满足上架和推送服务审核条件。首轮将优先把用户的 iQOO 设备加入测试设备名单，不宣称已具备面向所有 vivo 用户的正式推送资格。
- 聊天即时消息应在 vivo 平台申请并按要求使用系统消息/IM 分类；不得把系统消息能力用于营销通知。
- vivo 推送接口对超量返回码有明确限流要求，发送量超限后当天应停止继续调用，不进行高频重试。
