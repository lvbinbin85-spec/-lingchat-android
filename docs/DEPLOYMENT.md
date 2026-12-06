# 夏小集云端部署（测试环境）

服务端代码已经通过 CI 的数据库、REST 消息、WebSocket 双客户端和 Docker 构建测试。它目前尚未发布到公网。本文件说明如何建立一个测试环境。

## 资源选择

- API：Render Docker Web Service，Singapore，Free。
- 数据库：Neon Free PostgreSQL，建议创建在 Singapore 区域。
- Render 配置会自动生成 JWT_SECRET；数据库连接串由部署者在 Render 首次建立 Blueprint 时填写，不要写入 GitHub 仓库或发到聊天消息中。

## 开通步骤（手机浏览器也可完成）

1. 在 Neon 注册并创建一个 PostgreSQL 项目，区域选择 Singapore。
2. 打开 Neon 项目的 Connect 页面，复制 PostgreSQL connection string。优先使用 pooled connection string，并确认字符串包含 sslmode=require。这个连接串包含数据库密码，不能公开。
3. 在 Render 注册并连接 GitHub 账号，授权访问 lvbinbin85-spec/-lingchat-android 仓库。
4. 在 Render Dashboard 选择 New → Blueprint，选择这个仓库的 main 分支。
5. Render 读取仓库根目录的 render.yaml。首次创建时，会提示填写 DATABASE_URL；把 Neon connection string 粘贴到这个密钥输入框。JWT_SECRET 会自动生成。
6. 确认创建 xiaxiaoji-api 服务。镜像启动时会自动执行数据库迁移。
7. 部署成功后，复制 Render 分配的 https://...onrender.com 地址，在浏览器打开 /healthz。正常结果应显示 status: ok 和 database: connected。

不要把 Neon connection string、数据库密码或 JWT_SECRET 发给任何人，也不要放在 Android 客户端、README 或 GitHub commit 里。

## 免费版限制

Render Free Web Service 在 15 分钟没有 HTTP 请求或 WebSocket 消息后会休眠；收到请求或新 WebSocket 连接时会唤醒，通常要等待约一分钟。免费服务可能被重启，不能作为正式商用承诺。Neon Free 有每项目 1 GB 存储、100 CU-hours/月等配额；额度耗尽可能暂停计算资源。真实用户规模增长前应升级并配置备份、监控、速率限制和安全审核。

## 部署后尚需完成的工程工作

- Android 客户端接入实际 API 地址、在线注册/登录、Token 安全存储和网络错误处理。
- 短信验证码/邮箱验证、密码找回、账号封禁和用户隐私流程。
- 图片、语音、文件的对象存储及访问权限。
- 推送通知、群聊管理、消息送达状态、离线消息、消息撤回。
- 多实例 WebSocket 需要 Redis Pub/Sub 或等效分布式消息总线；目前在线连接保存在单个 Node 进程内。
- 数据库自动备份、监控告警、隐私政策、用户协议和合规评估。

测试 API 接口见 docs/API_CONTRACT.md。
