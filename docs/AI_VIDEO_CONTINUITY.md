# 夏小集 AI 连续剧情视频生成方案

> 状态：项目/角色/场景/分段基础已提交；数据库队列与 worker 内部接口已建立。尚未部署独立 worker，未启用任何新的视频供应商、未发起模型调用、未产生模型费用。

## 目标

在夏小集现有 AI 视频入口上增加连续剧情创作能力。用户可选择 5、10、15、30、60、120 秒；系统按供应商实际能力拆成多个片段，保持角色、服装、场景、画面风格和声音尽可能一致，最后合成为一个可播放、可保存的视频。

## 当前代码基线（2026-12-18 检查）

- Android：Kotlin + Jetpack Compose，AI 视频入口位于 `MainActivity.kt`。
- 后端：`server/src/server.ts` 中已有 `POST /v1/ai/video` 与 `GET /v1/ai/video/:jobId`。
- 当前视频适配器直连 Agnes `/v1/videos`，单次时长校验为 4–12 秒。
- `VideoGenerationJob` 只记录单个供应商任务；没有项目/分段/参考素材/合成任务的数据结构。
- `AGNES_VIDEO_ENABLED` 默认关闭，文档明确要求未确认价格与额度前不得开启。
- 当前仓库没有已确认的 MiniMax H3 适配器，也不能据此认为 H3 已接通。
- 视频结果通过现有 S3 兼容私有对象存储保存。Render/存储/模型服务的实际配置必须在部署前核验。

## 用户体验

1. 创建视频项目：填写剧情、选择时长、画幅（16:9 / 9:16 / 1:1）和风格。
2. 角色设定：保存角色参考图及文字设定（脸型、发型、年龄感、服装、配饰、声音描述）；一个项目可有多个角色。
3. 场景设定：保存场景参考图、地点、时间、天气、光线和色调。
4. 分镜规划：将总时长切成若干段，每段有独立镜头提示词、动作、对白/音频要求和前后衔接说明。
5. 连续生成：每段完成后提取末帧，作为下一段的连续性参考；同时附带角色/场景参考素材和统一风格提示。
6. 自动检查：检测缺失片段、时长/画幅不一致、任务失败和素材不可用；不满足条件时重试或暂停等待用户处理。
7. 合成与交付：按顺序拼接片段，统一画幅、帧率、音频采样率和音量；生成最终 MP4，并提供预览、保存和分享。

## 时长与分段策略

目标时长不是单次模型请求时长。分段长度由所选供应商的能力声明决定，不在业务逻辑中写死为 H3 的能力。初始目标：

| 成片时长 | 规划方式（示例） |
| --- | --- |
| 5 秒 | 1 段 |
| 10 秒 | 1 段或按供应商限制拆分 |
| 15 秒 | 1 段或按供应商限制拆分 |
| 30 秒 | 2 × 15 秒 |
| 60 秒 | 4 × 15 秒 |
| 120 秒 | 8 × 15 秒 |

实际每段必须服从供应商实时文档、账号权限和响应参数。不得通过伪造时长参数突破供应商限制。

## 后端领域模型建议

- `VideoProject`：用户、总提示词、目标时长、画幅、分辨率、风格、整体状态。
- `VideoCharacterReference`：项目、角色名、描述、参考素材对象键、版本号。
- `VideoSceneReference`：项目、场景描述、参考素材对象键、版本号。
- `VideoSegment`：项目、顺序、时长、镜头提示词、状态、供应商任务 ID、首帧/末帧对象键、视频对象键、错误信息。

### 已提交的 API 基础

- `POST /v1/ai/video/projects/:projectId/queue`：仅允许项目所有者排队；校验已添加的人物/场景参考图是否上传完成；把可执行片段状态持久化为 `QUEUED`。接口明确提示 worker 尚未启用，不会假装已开始生成。
- `POST /internal/ai/video/segments/claim`：通过 `VIDEO_WORKER_TOKEN` 保护，使用 PostgreSQL 行锁与 `SKIP LOCKED` 原子领取任务；只领取前序片段均已完成的最早片段，避免并发生成破坏剧情连续性；后续片段自动取得上一段末帧对象键作为首帧参考。
- `POST /internal/ai/video/segments/:segmentId/result`：worker 回传完成/失败；完成时检查视频与末帧对象确实存在于私有存储，并验证内容类型；更新分段与项目状态。
- 参考图上传使用短时签名 URL；对象键按用户/项目/人物或场景隔离，预览 URL 也只对项目所有者签发。

以上只是可持久化的任务编排接口，不代表已有后台 worker 或真实模型适配器。
- `VideoGenerationJob`：保留为供应商单段任务记录，增加项目/分段关联；旧数据需兼容。
- `VideoAssemblyJob`：项目、状态、合成输出对象键、失败原因、重试次数。

所有项目和素材都必须以认证用户为边界；每个读取、更新、删除和下载动作都校验所有权。供应商密钥仅存在服务端环境变量中。

## 供应商适配器

定义统一能力接口，至少包含：
- 能力声明：单段最短/最长时长、画幅、分辨率、文生/图生/参考素材能力。
- 创建任务、查询任务、取消任务（若供应商支持）。
- 输入参考图、首帧/尾帧、视频/音频参考的数量和大小限制。
- 统一状态：WAIT、RUN、DONE、FAIL、CANCELLED。

MiniMax H3 只能作为后续可选适配器；在核实官方 API 接入方式、当前账号权限、价格/额度和许可条件，并获得费用确认前，不配置密钥、不发送请求、不启用功能。不得绕过官方访问控制或抓取未授权内容。

## 队列、合成和扩展

- 生成与合成必须是可恢复的后台任务；不能依赖 Android 页面一直保持前台。
- 使用数据库持久化状态、幂等键和有限重试，避免重复扣费或重复创建供应商任务。
- 同一项目按分段顺序串行或受控并发；同一用户设置任务数和每日额度上限。
- 生产规模扩展前需要独立 worker/队列、分布式锁和可观测性；不能把单个 Node 进程内存 Map 当作可靠队列。
- FFmpeg/等效工具负责提取末帧、统一编码和拼接。部署前必须验证 worker 可用的二进制、CPU/内存/磁盘、临时文件清理和对象存储带宽。
- 不得在没有容量与成本核算的情况下承诺 10,000 用户同时生成。

## 连贯性策略与限制

- 固定角色/场景参考素材及其版本，整个项目保持不变。
- 每段提示词自动附带统一角色描述、服装、场景、色调、镜头语言和负面约束。
- 将上一段末帧作为下一段首帧/参考帧（仅在供应商支持时）；必要时先做镜头过渡帧。
- 对白、配乐和环境声保存独立音轨规划，最终统一音量、采样率和淡入淡出。
- 参考图与末帧续接只能提高一致性，无法保证每帧完全一致；跨段人物脸部、动作、声音仍可能漂移，需提供预览和重做单段能力。

## 分阶段实施与验收

### Phase 1：安全基础
- 建立项目/角色/场景/分段数据模型与迁移。
- 增加项目 CRUD、分段规划和状态查询 API。
- 旧的单段视频接口继续兼容；默认视频功能仍关闭。
- 测试用户隔离、幂等、迁移回滚、失败状态和重试上限。

### Phase 2：分段编排（进行中）
- [x] 项目任务排队、数据库持久化状态。
- [x] 内部 worker 原子领取任务，按前序片段完成顺序串行推进。
- [x] 上一段末帧对象键传递给下一段；worker 完成回调验证输出对象。
- [ ] 独立 Render worker 服务、租约/超时回收与有限重试。
- [ ] provider-neutral 适配器接口及 mock provider 自动化测试。
- [ ] FFmpeg 末帧提取、片段拼接和最终成片状态。

### Phase 3：合成与 Android
- 增加 worker 合成任务与私有对象存储输出。
- Android 增加项目创建、角色/场景参考、分镜进度、失败重试、预览与保存。
- 对 30/60/120 秒成片做端到端验收。

### Phase 4：真实模型启用
- 仅在用户明确确认供应商、费用/免费额度、账号权限和部署资源后启用真实 provider。
- 先用内部测试账号做小规模验收，再逐步开放配额。

## 本次不做的事

- 不擅自开启现有 Agnes 视频服务。
- 不自动创建或使用 MiniMax 付费 API。
- 不把开源权重等同于免费算力或无限生成。
- 不承诺无缝一致或无限并发。


# Video continuity worker — mock phase

## Scope

The current worker executable is intentionally limited to a no-charge mock provider. It claims one persisted segment at a time through the authenticated internal API and reports a deterministic failure. This exercises worker authentication, lease ownership, result submission, and the server's bounded retry path.

**It does not generate, upload, or pretend to complete a playable video.** It must not run in production.

## Local/staging-only run

Build the server first, apply migrations, and configure the API with a random `VIDEO_WORKER_TOKEN` of at least 32 characters. Then run the worker outside production with:

- `NODE_ENV=development`
- `VIDEO_MOCK_WORKER_ENABLED=true`
- `VIDEO_PROVIDER=mock`
- `API_BASE_URL=https://your-staging-api.example`
- `VIDEO_WORKER_TOKEN` set to the same secret as the API

Run `npm run worker:video:mock`. Stop it with SIGINT/SIGTERM. The worker polls the durable queue; empty queues sleep between polls.

## Safety gates

- The process exits immediately when `NODE_ENV=production`.
- The only supported provider value is `mock`.
- The mock returns a failure result and creates no media objects.
- The server retries failed segments up to three total attempts. The final attempt is marked failed.
- Do not add this mock worker as a production Render service.

## Next implementation gate

Add a real provider adapter only after API credentials, supported durations, rights/terms, per-second pricing, and an explicit spend limit are confirmed. Then add media-object upload, heartbeat renewal for long provider calls, provider polling/webhooks, FFmpeg validation/assembly, and end-to-end tests with playable output fixtures.
