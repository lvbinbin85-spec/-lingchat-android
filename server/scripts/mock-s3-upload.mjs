import { createHash } from "node:crypto";
import http from "node:http";

let lastUpload = null;
const server = http.createServer(async (request, response) => {
  const url = new URL(request.url ?? "/", "http://127.0.0.1:8090");
  if (request.method === "GET" && url.pathname === "/healthz") {
    response.writeHead(200, { "content-type": "application/json" }).end(JSON.stringify({ ok: true }));
    return;
  }
  if (request.method === "GET" && url.pathname === "/__last-upload") {
    response.writeHead(200, { "content-type": "application/json" }).end(JSON.stringify(lastUpload ?? {}));
    return;
  }
  if (request.method === "PUT" && url.pathname.startsWith("/xiaxiaoji-ci/")) {
    const chunks = [];
    let size = 0;
    for await (const chunk of request) {
      const bytes = Buffer.from(chunk);
      chunks.push(bytes);
      size += bytes.length;
    }
    const body = Buffer.concat(chunks);
    lastUpload = {
      method: request.method,
      path: decodeURIComponent(url.pathname),
      contentType: request.headers["content-type"] ?? null,
      contentEncoding: request.headers["content-encoding"] ?? null,
      transferEncoding: request.headers["transfer-encoding"] ?? null,
      awsContentSha256: request.headers["x-amz-content-sha256"] ?? null,
      awsDecodedContentLength: request.headers["x-amz-decoded-content-length"] ?? null,
      awsTrailer: request.headers["x-amz-trailer"] ?? null,
      contentLength: request.headers["content-length"] ?? null,
      size,
      bodyPreview: body.toString("utf8").slice(0, 160),
      sha256: createHash("sha256").update(body).digest("hex")
    };
    response.writeHead(200, { etag: '"ci-upload-ok"' }).end();
    return;
  }
  response.writeHead(404, { "content-type": "application/json" }).end(JSON.stringify({ error: "not_found" }));
});
server.listen(8090, "127.0.0.1");
