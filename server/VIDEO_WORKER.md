# 夏小集视频生成工作进程（MiniMax-H3）

此工作进程与 API 分开运行。API 只负责写入任务队列；只有显式启动本工作进程并配置 H3 凭据后，才会调用可能计费的 MiniMax 视频接口。

## 必需环境变量

- `API_BASE_URL`：夏小集 API 的 HTTPS 地址。
- `VIDEO_WORKER_TOKEN`：与 API 服务一致的随机密钥，至少 32 个字符。
- `VIDEO_PROVIDER=minimax-h3`：明确选择真实 H3 提供方。
- `MINIMAX_API_KEY`：MiniMax Open Platform 的视频 API Key。
- `AWS_ENDPOINT_URL_S3`
- `AWS_ACCESS_KEY_ID`
- `AWS_SECRET_ACCESS_KEY`
- `AWS_REGION`：可选，默认 `ap-southeast-1`。
- `XIA_XIAOJI_STORAGE_BUCKET`

## 启动

在 server 目录完成依赖安装和构建后运行：

```sh
npm run build
npm run worker:video:minimax-h3
```

Docker runtime 镜像已包含 FFmpeg，用于从已保存的 MP4 提取最后一帧。工作进程只读取当前租约任务，并在生成、下载、存储和帧提取期间持续续租；租约失效时会中止可取消的操作，且不会提交过期租约结果。

## 费用与上线保护

- 不配置 `MINIMAX_API_KEY` 时工作进程拒绝启动。
- 不设置 `VIDEO_PROVIDER=minimax-h3` 时拒绝启动。
- 本工作进程不应与 API 服务共用同一个进程。
- 目前未将它加入 Render Blueprint，也未部署或触发任何真实生成请求。
- MiniMax 按账户实际服务方案计费；上线前需在 MiniMax 控制台确认视频服务权限、价格、额度与限流。
- H3 单段时长为 4–15 秒；项目长视频必须按段排队。首帧续接与参考图输入是互斥模式，当前实现优先使用上一段末帧续接，并把人物/场景文字描述附加到提示词中。
