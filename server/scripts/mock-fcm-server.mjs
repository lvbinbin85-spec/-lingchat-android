import { createServer } from "node:http";

const received = [];

function sendJson(response, statusCode, payload) {
  response.writeHead(statusCode, {
    "content-type": "application/json",
    "cache-control": "no-store"
  });
  response.end(JSON.stringify(payload));
}

const server = createServer(async (request, response) => {
  if (request.method === "GET" && request.url === "/healthz") {
    sendJson(response, 200, { status: "ok" });
    return;
  }

  if (request.method === "POST" && request.url === "/oauth") {
    let body = "";
    for await (const chunk of request) body += chunk;
    if (!body.includes("urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Ajwt-bearer")) {
      sendJson(response, 400, { error: "invalid_grant" });
      return;
    }
    sendJson(response, 200, { access_token: "ci-fcm-access-token", expires_in: 3600 });
    return;
  }

  if (request.method === "POST" && request.url === "/fcm/projects/xiaxiaoji-ci/messages:send") {
    let body = "";
    for await (const chunk of request) body += chunk;
    try {
      const parsed = JSON.parse(body);
      if (request.headers.authorization !== "Bearer ci-fcm-access-token" || !parsed.message?.token) {
        sendJson(response, 401, { error: { status: "UNAUTHENTICATED" } });
        return;
      }
      received.push(parsed.message);
      sendJson(response, 200, { name: "projects/xiaxiaoji-ci/messages/" + received.length });
    } catch {
      sendJson(response, 400, { error: { status: "INVALID_ARGUMENT" } });
    }
    return;
  }

  if (request.method === "GET" && request.url === "/__test/messages") {
    sendJson(response, 200, { messages: received });
    return;
  }

  sendJson(response, 404, { error: "NOT_FOUND" });
});

server.listen(9090, "127.0.0.1", () => {
  process.stdout.write("Mock FCM server listening on 127.0.0.1:9090\n");
});
