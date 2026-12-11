# 一对一通话可靠性审计

最后核对：2026-12-12。

## 当前代码实现

- POST /v1/calls 创建好友一对一通话；后端检查会话成员/好友关系并发出实时通话邀请。
- 通话记录持久化到 PostgreSQL 的 RtcCall；当前数据库审计时 53 条通话记录全部为 ENDED，没有遗留 active/ringing 记录。
- Android 前台 WebSocket 在 Activity 进入后台时关闭，回到前台后重连并刷新通话状态；后台来电需要 FCM 通知通道。
- Android 有 P2pCallClient 和两个独立的 TextureViewRenderer（远端主画面、本机小窗）。本机视频轨道绑定到本机渲染器；客户端可记录摄像头帧、解码帧、EGL 首帧和 TextureView 更新状态。
- 服务端短时 P2P 信令票据限定 callId、用户和 peer；信令 WebSocket 验证签名、通话成员和有效期。
- 服务端 ICE 配置优先级：显式 RTC_ICE_SERVERS_JSON；否则在 Cloudflare TURN 凭据已配置且月度流量监控健康时申请短期 TURN；监控不健康/过期则回退 STUN。
- Cloudflare SFU 有单独的运行开关和 usage guard；不能只凭环境变量名字判断启用状态。

## 本轮源码审计与已做修改

- 0.9.53 修正本机预览 TextureView 透明度为 1，绑定摄像头轨道后取消 FPS reduction 并请求布局/绘制刷新。
- 增加首帧诊断，区分摄像头帧、远端解码帧、渲染器收到帧、EGL 首帧和 TextureView 更新。
- Cloudflare TURN 代码会在最近 10 分钟监控不健康或数据库不可用时 fail closed，回退 STUN。
- 当前生产数据库的流量监控记录在最近一次审计读取时为 monitor_ok=true、blocked=false；只能说明该时间点监控状态，不代表供应商连通性已实测。

## 仍未完成的真实设备验收

- 必须在两台真实 Android 设备上互相呼叫，分别验证两端本机预览和远端画面。
- 视频层面的通过条件：本机摄像头帧持续增长、远端收到视频包并解码、两个 EGL renderer 首帧都触发、两个 TextureView 实际显示；用户能看到真实画面，不以日志文字代替。
- 音频层面的通过条件：双方能互相听见；麦克风静音、听筒/扬声器切换和摄像头开关生效。
- 分别测试前台、后台、锁屏、网络切换和系统省电策略。
- 测试 Wi-Fi、移动数据和不同运营商 NAT；STUN/TURN 供应商 API 调用失败时必须显示可理解的诊断。
- 生产 Render 是单实例 Free 服务；服务重启会中断 WebSocket 和 P2P 信令，客户端重新协商不等于不中断服务。

## 不得宣称

- 不得因为 CI 编译、单元测试或一台设备的首帧日志成功，就宣称视频通话完全修复。
- 不得宣称全中国运营商网络均通过验收。
- 不得宣称提供多人通话或屏幕共享，除非对应实现和真实设备验收完成。
