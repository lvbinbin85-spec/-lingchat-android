# 夏小集服务端 API

本目录是夏小集当前 0.8.0 产品代码对应的服务端实现。它与 Android 客户端独立构建，通过 HTTPS REST API 和 WebSocket 提供服务。

## 技术架构

- Node.js 22、Fastify 5、TypeScript
- PostgreSQL 16、Prisma 7
- JWT 身份认证、bcryptjs 密码哈希、Zod 输入校验
- S3 兼容私有对象存储（AWS SDK）
- Agnes AI：聊天与图片生成；视频任务接口受功能开关控制

## 当前实现范围

- 账号注册、登录、个人资料和用户搜索
- 好友申请、接受、备注、分组、特别关心和屏蔽
- 单聊与群聊、群成员管理、消息历史、全文搜索、已读状态和消息撤回
- WebSocket 实时消息投递、心跳检测及实时通话信令\n- LiveKit WebRTC 一对一语音/视频通话 Token 签发与呼叫邀请、接听、拒绝、挂断接口（需配置 LiveKit 服务端密钥）
- 动态发布、点赞、评论与收藏
- 图片、语音和文件媒体的对象存储上传/下载接口
- Agnes AI 聊天、图片生成和可选视频任务接口

**钱包与支付说明：** 旧钱包 API 已从当前实现移除，`GET /v1/wallet` 不再提供（返回 404）。生产 Neon 数据库中的 `WalletAccount` 和 `WalletTransaction` 两张旧表也已按用户授权删除；没有接入真实支付、充值或转账能力。请勿把旧钱包数据表删除描述为支付能力上线。

## 主要接口

| 类别 | 路径 |
|---|---|
| 健康检查 | `GET /healthz` |
| 注册 / 登录 | `POST /v1/auth/register`、`POST /v1/auth/login` |
| 用户资料 / 搜索 | `GET /v1/me`、`PATCH /v1/me`、`GET /v1/users/search` |
| 好友 | `/v1/friends`、`/v1/friends/requests` |
| 会话与消息 | `/v1/conversations`、`/v1/messages/search`、`/v1/messages/:messageId/recall` |
| 实时消息 | `GET /v1/realtime`（WebSocket） |
| 动态与收藏 | `/v1/moments`、`/v1/favorites` |
| 媒体 | `/v1/media/upload-url`、`/v1/media/download`、`/v1/media/download-url` |
| AI | `/v1/ai/capabilities`、`/v1/ai/chat`、`/v1/ai/image`、`/v1/ai/video` |

所有用户业务接口（健康检查除外）均需按接口要求提供 Bearer Token。详细请求/响应字段以仓库根目录 `docs/API_CONTRACT.md` 和实现为准。

## 本地运行

需要 Docker Engine 和 Docker Compose：

```bash
cp .env.example .env
# 编辑 .env：设置足够强的 POSTGRES_PASSWORD 和至少 32 字符的 JWT_SECRET
docker compose up --build -d
curl http://localhost:8080/healthz
```

健康检查成功时返回 `status: ok`、`database: connected`。容器启动会先执行数据库迁移，再启动 API。停止容器可运行 `docker compose down`；不要随意使用 `docker compose down -v`，它会删除本地数据库卷。

常用开发命令（在本目录执行）：

```bash
npm install
npx prisma validate
npx prisma generate
npm run build
npx prisma migrate deploy
npm start
```

## 部署与环境变量

Render 服务以本目录为 Root Directory，使用本目录的 Dockerfile，跟踪仓库 `main` 分支。容器启动命令为：

```bash
npx prisma migrate deploy && node dist/server.js
```

至少需要配置：

- `DATABASE_URL`：PostgreSQL 连接串。
- `JWT_SECRET`：至少 32 个字符的强随机密钥。

按功能配置：

- `AGNES_API_KEY`、`AGNES_CHAT_MODEL`、`AGNES_IMAGE_MODEL`：Agnes 聊天/图片能力。
- `AWS_ENDPOINT_URL_S3`、`AWS_ACCESS_KEY_ID`、`AWS_SECRET_ACCESS_KEY`、`AWS_REGION`、`XIA_XIAOJI_STORAGE_BUCKET`：S3 兼容私有媒体存储。
- `AGNES_VIDEO_ENABLED`、`AGNES_VIDEO_MODEL`：可选视频任务。当前 Render 环境已将 `AGNES_VIDEO_ENABLED` 设为 `false`；没有费用确认不得开启。
- `CORS_ORIGIN`：仅浏览器 Web 客户端需要时配置为精确来源列表；原生 Android 不受浏览器 CORS 限制。
- `PORT`、`HOST`：监听配置；Render 会提供端口。

完整供应商说明见根目录 `docs/EXTERNAL_SERVICES.md`。密钥只存放在服务端环境变量中，不能写入 Git、客户端或聊天记录。

## 安全与架构限制

- 服务默认检查 JWT 密钥长度，密码使用 bcryptjs 哈希，路由有速率限制和请求参数校验。
- 媒体桶应保持私有，访问通过已鉴权接口或短时效预签名 URL 完成。
- WebSocket 连接注册表目前保存在单个 Node 进程内。横向扩展到多实例前，必须接入 Redis Pub/Sub 或等效共享事件总线。
- Render Free 实例可能休眠或重启，不应承诺高可用 SLA。
- 后台远程来电推送（FCM）、端到端加密、手机号/邮箱所有权验证和真实支付尚未完成。RTC 通话使用 LiveKit，但必须在 Render 环境添加 `LIVEKIT_URL`、`LIVEKIT_API_KEY`、`LIVEKIT_API_SECRET`；当前仅处理应用前台在线时的呼叫邀请，且呼叫振铃状态保存在单实例内存中。正式商用前还需安全审计、隐私/用户协议及地区合规评估。

## 测试

GitHub Actions 的 `.github/workflows/backend.yml` 会运行依赖审计、Prisma 校验与生成、TypeScript 构建、全量迁移、API 健康检查、账号/好友/消息/WebSocket/动态/收藏/撤回烟测、钱包接口移除检查、未配置 AI/媒体时的 fail-closed 检查，以及 Docker 镜像构建。


## 小说模块（正版合作 + 原创书库）

小说 API 已提供登录用户书库查询、详情、章节目录/正文、书架收藏和跨设备阅读进度接口。原创内容管理接口使用 Render 环境变量 `NOVEL_ADMIN_TOKEN` 单独保护：创建作品、上传章节、发布作品。默认所有作品均不公开，必须明确发布后才会出现在客户端。

正版供应商接入采用适配器边界：每家供应商签约后配置独立 provider adapter，保存 providerBookId、授权地域/期限/权利状态。当前没有任何供应商 API 凭据或内容授权，因此不会伪造主流平台书籍、抓取其他 App 的正文，也不会把第三方平台名称冒充为已接通。
