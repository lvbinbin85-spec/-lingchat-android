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
