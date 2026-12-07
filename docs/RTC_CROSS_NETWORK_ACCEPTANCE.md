# 一对一好友通话：跨网络可靠性验收计划

## 范围与产品约束

本计划只覆盖两个已互加好友之间的独立一对一语音/视频通话。好友列表可以有任意数量的好友，但一次通话只能有主叫和一个指定被叫。不得把多个好友拉入同一通话，也不得把三人房间当作一对一通话的实现或验收依据。

当前分支只验收两个已互加好友之间的一对一通话；不把多人/群组通话纳入本分支范围。

目标网络范围：中国移动、中国联通、中国电信、中国广电，以及 Wi-Fi。跨省/跨城市是测试场景，不代表仅凭客户端代码即可保证任何网络条件下必然连通。

## 当前已知阻塞

- Cloudflare SFU 通话后端已提供独立 TURN ICE 凭证接口；但 Render 当前生产服务仍部署 main，Cloudflare App/TURN Key 是否配置（含环境组）尚未验证，因此当前不能认定生产环境已启用 TURN。P2P 备用链路仍需独立 TURN 配置。
- Android 前台通话链路不等于后台、锁屏来电可用；FCM 来电通知仍需单独实现和验证。
- 当前后端可按配置选择 Cloudflare Realtime SFU 或 LiveKit；P2P Worker 是另一条信令/媒体链路，不能与 SFU TURN 配置混为一谈。
- 目前没有真实双机、四运营商的端到端验收记录。CI 编译通过不能替代真实设备测试。

## 网络组合测试矩阵

每项都使用两台真实 Android 手机、两个不同测试账号和已互加好友关系。记录两端运营商、城市、网络类型、设备型号、Android 版本、时间、信令结果、ICE 结果、媒体首帧/首音时间、丢包/抖动、是否发生重连。

| 主叫网络 | 被叫网络 | 语音 | 视频 | 备注 |
|---|---|---|---|---|
| 移动 4G/5G | 联通 4G/5G | 待测 | 待测 | 跨运营商 |
| 移动 4G/5G | 电信 4G/5G | 待测 | 待测 | 跨运营商 |
| 移动 4G/5G | 广电 4G/5G | 待测 | 待测 | 跨运营商 |
| 联通 4G/5G | 电信 4G/5G | 待测 | 待测 | 跨运营商 |
| 联通 4G/5G | 广电 4G/5G | 待测 | 待测 | 跨运营商 |
| 电信 4G/5G | 广电 4G/5G | 待测 | 待测 | 跨运营商 |
| 各运营商移动网络 | Wi-Fi | 待测 | 待测 | 双向分别测试 |
| Wi-Fi | Wi-Fi | 待测 | 待测 | 同网及异地 Wi-Fi 分开记录 |

每个组合至少执行：主叫拨打、被叫接听、被叫拒绝、主叫取消、任一方挂断、无人接听超时、连续多次拨打。移动网络组合应尽量覆盖不同城市和不同 NAT 环境。

## 必测恢复场景

1. 通话中从 Wi-Fi 切换到移动网络，再切回 Wi-Fi。
2. 通话中短暂断网后恢复。
3. 弱网、高延迟、抖动和丢包下持续通话。
4. 被叫锁屏、切后台、进程被系统回收时的来电行为。
5. 主叫或被叫切换前后台、屏幕熄灭后音频路由仍正确。
6. ICE 直连失败时，验证是否能按配置切换到 TURN relay；若无 TURN，不得将该场景标记为通过。
7. 重连期间不重复创建多条媒体会话；恢复后双方通话状态一致。
8. 连续拨打/挂断后，不残留麦克风、摄像头、音频焦点或服务端通话状态。

## 验收门槛

- 每次通话的参与者必须严格等于发起者和被邀请的那一位好友。
- 非参与者不得接收媒体或加入该通话；好友数量增加不得改变既有一对一通话路由。
- 接听、拒绝、取消、超时、挂断的状态在双方客户端一致，且服务端鉴权验证双方身份。
- ICE 状态、候选类型（host/srflx/relay）、失败原因和重连次数应可观测，但不得记录媒体内容或认证密钥。
- TURN 配置必须使用短期凭证；长期 TURN 密码、Cloudflare/LiveKit API Secret 不得写入 Android 包或仓库。
- 每个运营商组合的语音和视频分别记录结果；未实测项目保持“待测”，不能推断为通过。
- 只有真实设备测试、后台来电验证和弱网恢复均通过后，才可将对应能力标记为可用。

## 下一步实施顺序

1. 对照实际 Android 源码、后端路由和 Cloudflare Worker，确认当前分支实际采用的唯一信令/媒体链路。
2. 确定并配置 TURN 服务及短期凭证签发接口；未获费用授权前不启用付费资源。
3. 实现/核验 ICE 失败后的 relay 路径与网络切换恢复状态机。
4. 独立补齐 FCM 后台/锁屏来电。
5. 先完成两台设备的一对一语音/视频，再逐项执行上面的四运营商和 Wi-Fi 矩阵。
6. 本分支只以一对一通话为验收对象；不将群聊通话加入本次范围。

## 结果记录模板

每轮测试记录日期、测试编号、两端城市/运营商/网络、设备与系统版本、语音或视频、呼叫方向、接通耗时、候选路径（直连/relay）、通话时长、断线次数、恢复耗时、音视频质量、最终结果和缺陷链接。

## 2026-12-07 部署核查记录

本次只读核查了 Render API 服务 `xiaxiaoji-api-difc`：

- 当前 Render 服务部署分支是 `main`，不是本功能开发分支 `feature/one-to-one-only`；因此本分支的单人通话限制和 Android TURN 日志改动尚未自动部署到该服务。
- Render 服务变量名称列表中未看到以下 Cloudflare 配置：`CLOUDFLARE_REALTIME_APP_ID`、`CLOUDFLARE_REALTIME_APP_SECRET`、`CLOUDFLARE_TURN_KEY_ID`、`CLOUDFLARE_TURN_KEY_SECRET`。变量列表不显示变量值，也可能不包含环境组继承变量；部署前仍需在 Dashboard 核实环境组。
- 同一变量名称列表也未看到 `LIVEKIT_URL`、`LIVEKIT_API_KEY`、`LIVEKIT_API_SECRET`。如果这些变量没有通过环境组提供，当前后端将无法选择可用的媒体通道。
- Cloudflare TURN 凭证接口只有在 TURN Key ID 与 Secret 同时配置时才会签发短期凭证；否则接口只返回 STUN 配置，不能覆盖对称 NAT / 运营商级 NAT 等受限网络。
- 本次没有修改 Render 服务分支、环境变量或部署，也没有创建付费 TURN 资源，以免未经确认影响当前线上服务或产生费用。

### 部署前需要完成

1. 在 Cloudflare Realtime 控制台创建/确认 Realtime App，并取得 App ID 与 App Secret。
2. 创建/确认 TURN Key，并取得 Key ID 与 Key Secret；将其作为 Render Secret 保存，绝不能提交到 Git 或 APK。
3. 在 Render Dashboard 核对是否存在环境组继承的 LiveKit/Cloudflare 变量。
4. 先将本分支后端代码通过独立 staging 服务部署验证；不要直接把现有生产服务从 `main` 切换到开发分支。
5. 只有确认费用和资源方案后才启用可能产生费用的媒体资源；配置完成后调用 ICE 配置接口，确认返回短期 TURN username/credential，再进行双手机 relay 实测。

变量列表只证明“服务直接配置的变量名”；未验证环境组、Cloudflare 控制台凭据和实际凭证签发结果前，不应将 TURN 标记为已启用。


## Cloudflare Realtime 免费额度与费用保护

- Cloudflare Realtime SFU 与 TURN 共用每月前 1,000 GB 出站流量免费额度，不是各自独立 1,000 GB；超出部分按官方当前价格 $0.05/GB 计费。SFU/TURN 的计费以 Cloudflare 发往客户端的出站流量为主。
- 本项目不得把“免费额度”描述为永久免费或绝对不会产生费用。部署前应在 Cloudflare 账单页核对 Realtime 用量，并设置账户预算提醒；预算提醒只通知、不阻止用量，也不是硬性费用上限。
- 在未获用户明确授权前，不启用任何按量超额付费方案，不创建额外付费资源；如果账户没有可用的强制 Realtime 用量上限，必须将其明确告知，不能声称代码已经实现硬性账单封顶。
- Realtime App ID/App Secret 与 TURN Key ID/Key Secret 是不同凭据，分别放入 Render Secret/环境组；绝不写入 Git、Android APK 或聊天。TURN ICE 凭证由后端为已接听且仍处于 ACCEPTED 状态的一对一通话参与者签发，短期凭证只下发给该通话参与者。
- 缺少 TURN 时接口只返回 STUN 并标记 turnConfigured=false；这只能尝试直连，不代表能够穿透对称 NAT 或运营商级 NAT。客户端必须明确显示未启用中继。
- 参考 Cloudflare 官方定价与预算提醒说明：
  - https://developers.cloudflare.com/realtime/sfu/platform/pricing/
  - https://developers.cloudflare.com/billing/manage/budget-alerts/


### Cloudflare Realtime 紧急停用开关

- Render 后端新增环境变量 `CLOUDFLARE_REALTIME_ENABLED`。正常启用时可不设置或设为 `true`；需要紧急停止时，在 Render Dashboard 将其设为 `false` 并保存部署。
- 关闭后，新呼叫不会再选择 Cloudflare；若 LiveKit 已配置，会回退到 LiveKit，否则新呼叫返回服务不可用。Cloudflare SFU API 与 TURN 凭证接口也会拒绝后续请求。
- 后端每 15 秒检查一次，并向当前 Cloudflare 通话双方发送结束事件、清除应用侧通话状态；客户端收到事件后应关闭本地媒体连接。此开关用于紧急止损，不是精确的 1,000 GB 计量器。
- Cloudflare 官方公开的 Realtime TURN GraphQL Analytics 能提供 TURN egressBytes（约 30 秒可见），但不是 SFU+TURN 整体账单的权威实时计量；不得只用 TURN Analytics 的数值代表全部 Realtime 用量。
- Cloudflare Billable Usage API（`GET /accounts/{account_id}/billable-usage`）可程序化读取账户按产品拆分的用量/费用，但官方说明目前按日更新，不是实时数据。可用于日级审计和触发保守熔断，不能保证在准确达到 1,000 GB 的瞬间停止。
- 因此，当前版本可以做到人工触发的快速熔断；尚不能声称能在整个 Cloudflare Realtime 账户累计到某个精确 GB 数时自动、零超额地停止。要实现自动阈值，还需可靠取得账户级 SFU+TURN 用量并考虑统计延迟、其他应用共用额度和正在进行的媒体流量。
