# 夏小集 API 接口约定（第一阶段）

基础地址由实际部署环境提供，所有认证接口使用 HTTPS。除注册、登录和健康检查外，接口均使用：

\`\`\`
Authorization: Bearer <accessToken>
Content-Type: application/json
\`\`\`

## 账号

### POST /v1/auth/register

请求：

\`\`\`json
{
  "identifier": "user@example.com",
  "displayName": "夏小集用户",
  "password": "至少8位的密码"
}
\`\`\`

成功返回 \`accessToken\`、\`tokenType\`、\`user\`。identifier 当前可用于手机号或邮箱文本，但本版本不发送验证码，不验证手机号/邮箱所有权。

### POST /v1/auth/login

请求：\`{"identifier":"...","password":"..."}\`。成功返回同样的 token 结构。

### GET /v1/me

返回当前登录用户资料。

## 好友

- \`GET /v1/users/search?q=关键词\`
- \`POST /v1/friends/requests\`：\`{"receiverId":"用户ID"}\`
- \`GET /v1/friends/requests\`
- \`POST /v1/friends/requests/{requestId}/accept\`
- \`GET /v1/friends\`

## 会话与消息

- \`POST /v1/conversations\`：\`{"participantIds":["其他用户ID"],"title":"可选群名"}\`
- \`GET /v1/conversations\`
- \`GET /v1/conversations/{conversationId}/messages?limit=50&before=ISO时间\`
- \`POST /v1/conversations/{conversationId}/messages\`：\`{"content":"消息内容"}\`


## 实时语音/视频通话

仅支持好友单聊的一对一通话。客户端先请求服务端取得 LiveKit 短期 Token，再使用 WebRTC 加入媒体房间；LiveKit API Secret 只能保存在服务端环境中。

- `POST /v1/calls`：请求体 `{"conversationId":"会话ID","mediaType":"AUDIO|VIDEO"}`；返回 `callId`、`roomUrl`、`token`。
- `POST /v1/calls/{callId}/accept`：接听邀请，返回同一房间的接听方 Token。
- `POST /v1/calls/{callId}/reject`：拒绝来电。
- `POST /v1/calls/{callId}/end`：任一通话参与者挂断。

现有 WebSocket 会推送 `call.invite`、`call.accepted`、`call.rejected`、`call.ended` 事件。呼叫邀请 45 秒未接听会自动超时。需要在 Render 服务环境变量设置 `LIVEKIT_URL`、`LIVEKIT_API_KEY`、`LIVEKIT_API_SECRET`；缺少配置时接口返回 `503 RTC_NOT_CONFIGURED`。当前邀请振铃状态保存在 API 单进程内存中，客户端前台在线时接收来电；后台来电推送需后续接入 FCM。

## WebSocket

连接：\`wss://实际域名/v1/realtime\`，握手请求头带 Bearer token。

客户端发送：

\`\`\`json
{"type":"message.send","conversationId":"会话ID","content":"你好"}
\`\`\`

服务端广播：

\`\`\`json
{"type":"message.created","message":{"id":"...","conversationId":"...","senderId":"...","content":"你好","createdAt":"..."}}
\`\`\`

错误事件：\`{"type":"error","code":"INVALID_MESSAGE|NOT_A_MEMBER|BAD_PAYLOAD"}\`。

## 文件与媒体上传

客户端先调用 `POST /v1/media/upload-url`（Bearer 认证），请求 `fileName`、`contentType` 和 `size`。返回值包含 `key` 与短时 `uploadTicket`。旧版客户端仍可使用 `uploadUrl`，新版本必须使用代理接口：

- `PUT /v1/media/upload`
- 请求头：`Authorization: Bearer <accessToken>`
- 请求头：`Content-Type: application/octet-stream`
- 请求头：`X-Upload-Ticket: <uploadTicket>`
- 请求头：`X-Upload-Content-Type: <原始文件 MIME 类型>`
- 请求体：原始文件字节流，必须与票据中的文件大小一致；单文件上限 100MB。

服务器验证当前账号、票据签名、有效期、对象路径、MIME 类型和文件长度后，以流式方式写入对象存储，不会把整个文件一次性读入内存。成功返回 `201 { success, key, size }`。票据不匹配返回 `403`，文件长度或类型不匹配返回 `400`，存储服务写入失败返回 `502`，并在服务端日志记录上游状态码及错误代码（不记录上传票据、完整 URL 或密钥）。
