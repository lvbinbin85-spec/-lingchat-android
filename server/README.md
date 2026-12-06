# 夏小集云端服务（第一阶段）

这是独立于 Android 客户端的模块化单体服务，当前包括用户账号、好友申请、会话、消息历史和 WebSocket 实时消息基础能力。

## 本地/服务器部署

需要一台可访问的 Linux 主机，并安装 Docker Engine 与 Docker Compose。把本目录中的 \`.env.example\` 复制为 \`.env\`，设置两个强随机值：

- \`POSTGRES_PASSWORD\`：数据库密码。
- \`JWT_SECRET\`：至少 32 个字符的随机密钥。

然后在本目录运行：

\`\`\`bash
docker compose up --build -d
\`\`\`

首次启动会自动执行 Prisma 数据库迁移。检查服务：

\`\`\`bash
curl http://localhost:8080/healthz
\`\`\`

成功时应返回 API 服务与数据库均为 connected。线上部署必须在服务前配置 HTTPS/WSS 反向代理、防火墙和备份；不要把数据库端口公开到互联网。

## 当前 API

- \`POST /v1/auth/register\`：创建账号（账号标识+密码，不是短信验证）。
- \`POST /v1/auth/login\`：登录并获取 7 天有效的 Bearer token。
- \`GET /v1/me\`：当前用户资料。
- \`GET /v1/users/search?q=...\`：按昵称/账号查找用户。
- \`POST /v1/friends/requests\`：发送好友申请。
- \`GET /v1/friends/requests\`：查看收到的待处理申请。
- \`POST /v1/friends/requests/:requestId/accept\`：接受好友申请。
- \`GET /v1/friends\`：好友列表。
- \`POST /v1/conversations\`：创建单聊/群聊会话。
- \`GET /v1/conversations\`：会话列表。
- \`GET /v1/conversations/:conversationId/messages\`：读取消息历史。
- \`POST /v1/conversations/:conversationId/messages\`：发送文本消息。
- \`GET /v1/realtime\`：WebSocket 实时通道；连接时通过 Authorization: Bearer token 验证，发送 \`message.send\` 事件。

## 重要限制

本服务目前是可部署的第一阶段后端代码，不代表已经托管在线上。需要部署到有公网 HTTPS/WSS 地址的主机，才能让不同手机连接。尚未包含短信验证码、密码找回、推送通知、图片/语音/文件对象存储、端到端加密、消息撤回/送达状态、AI 服务和支付能力。正式商用前还需进行安全审计、隐私政策/用户协议、数据备份与地区合规评估。
