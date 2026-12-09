# 夏小集推送链路审计记录

审计分支：`feature/one-to-one-only`

## 结论

未发现按手机号、固定用户 ID、特定好友或测试账号放行消息推送的白名单。服务端以会话成员的 `userId` 为收件人，并将消息/来电推送发送到该用户在 `PushDevice` 中登记的全部设备 token。

因此，“某台手机可以收到、另一台手机收不到”的直接判定点是：**未成功登记到服务器的手机不会出现在接收设备列表中**。生产日志曾记录目标账号为 0 台登记设备时，来电推送被正常跳过。另一台手机的截图显示 FCM token 获取异常 `SERVICE_NOT_AVAILABLE`。

## 已修复的代码问题

1. Android 获取 FCM token 增加有限次数、退避重试；设备登记 HTTP 请求对网络错误、408、429 和 5xx 有限重试。
2. 设备登记与注销请求使用单线程队列，避免同一安装在退出/重登时出现 POST/DELETE 竞态；排队执行 POST 前再次核对当前登录 token，阻止旧账号的迟到回调重新绑定设备。
3. 设置页改为服务端核验“当前手机的 FCM token 是否属于当前账号”，并同时显示账号登记设备总数，不再只凭账号总数推断当前手机已登记。
4. REST 消息发送与 WebSocket `message.send` 现在共用同一条 FCM fan-out 路径。之前 WebSocket 的 `createMessage()` 只做实时 socket 广播，未触发离线 FCM。
5. FCM 发送增加网络/超时/限流/服务端临时错误重试，遇到 401 刷新 OAuth token 后重试。
6. 只有 FCM 明确返回 `UNREGISTERED` 才删除失效 token；不再把所有 HTTP 404 都当作设备 token 失效。
7. 新消息 FCM 通知现在遵循账号级“新消息通知”开关。
8. 正式 APK 发布流程将 Firebase Android 客户端配置设为硬性门槛；缺少配置时可以生成私有验证包，但不能发布到正式更新源。

## 自动化验收

Backend push validation 使用独立 PostgreSQL、临时 RSA 服务账号和模拟 FCM 端点，不读取或修改生产用户数据。测试建立三个测试账号、两个好友关系，并登记 sender 一台设备、friend A 两台设备、friend B 一台设备，验证：

- 当前手机登记核验与账号设备总数相互独立；
- REST 消息推送给 friend A 的两台设备，且不发送给 sender 或 friend B；
- WebSocket 消息也触发 FCM，并只发给正确好友；
- 来电推送发给被叫账号的所有已登记设备，不发送给其他账号；
- 多账号和多设备间的 token 关系互不串号。

已通过的 GitHub Actions 后端推送专项测试日志输出：`PUSH_VALIDATION_PASSED`。Android 编译和更新策略单元测试已通过；最后一轮 Android Lint 检查仍在运行，需以该轮流水线最终结果为准。

## 尚未解除的正式发布阻断项

在 0.9.13 和 0.9.14 的正式构建日志中，`FIREBASE_GOOGLE_SERVICES_JSON` 缺失，Android APK 因此未包含该 Firebase 项目的客户端配置。服务端 Firebase Admin 凭据与 Android 客户端配置是两份不同配置：仅有服务器端服务账号不能让 Android 手机获取 FCM 注册 token。

需要恢复与 Render 后端 Firebase Admin 服务账号**同一个 Firebase 项目**的 Android 配置文件 `google-services.json`，并确认其中 Android package 为 `com.lingchat.app`。正式发布工作流现已阻止缺少该配置的 APK 进入公开更新源。

自动化模拟只能证明服务端分发逻辑和账号隔离；不能替代真实手机在 Google Play 服务、通知权限、后台省电策略和实际移动网络上的验收。
