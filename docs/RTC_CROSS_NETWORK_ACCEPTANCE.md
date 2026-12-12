# 夏小集跨网络一对一通话验收标准

最后核对：2026-12-12。

## 目前具备的代码路径

- 一对一通话由 Fastify API 建立并持久化 call record。
- Android P2P 客户端使用 WebRTC；信令经过认证的 WebSocket。
- 服务端接受 RTC_ICE_SERVERS_JSON 自定义 ICE 配置。没有自定义配置时先提供 Cloudflare STUN。
- 若 Cloudflare TURN key 已配置，且数据库 cloudflare_usage_guard 在最近 10 分钟内 monitor_ok=true 并且 blocked=false，服务端会申请短期 TURN 凭证；否则回退 STUN。
- Cloudflare usage monitor 每 5 分钟轮询 TURN egress Analytics；监控缺失或失败时会阻止新 TURN relay，不会盲目继续使用。

## 最近一次监控快照

审计读取时 2026-12-11T20:03:43Z：当月 monitor_ok=true，blocked=false。此记录只是数据库中的最近检查时间，不是实时网络连通性测试，也不是 Cloudflare 账单硬上限验证。

## 真实验收矩阵（尚需执行）

| 用例 | 状态 | 通过标准 |
|---|---|---|
| 同一 Wi-Fi 下的主叫端/被叫端设备组合 | 待真机测试 | 双方能看到对方视频并听到声音 |
| Wi-Fi 与移动数据互通 | 待真机测试 | 视频、双向音频持续稳定 |
| 不同移动运营商 | 待真机测试 | 两端呼叫方向均通过 |
| NAT/企业网络 | 待真机测试 | TURN relay fallback 生效或给出明确失败提示 |
| 网络切换 | 待真机测试 | 网络变更后可恢复或明确结束 |
| 后台/锁屏来电 | 待真机测试 | FCM 提醒及时到达，点开后可接听 |
| 摄像头开关/前后切换 | 待真机测试 | 本地预览与远端画面同步改变 |
| 设备结束/重拨 | 待真机测试 | 不残留旧通话、不错误显示已接通 |

## 说明

- 当前 Render Free 是单实例，不保证服务进程重启或多实例扩容时信令无缝迁移。
- 不把 ICE connected、对方接听或 CI 通过作为通话业务验收成功。
- 不宣称任何运营商网络已通过，除非主叫端/被叫端真实设备组合在对应测试网络中完成双向结果记录。
