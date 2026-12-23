const { test } = require("node:test");
const assert = require("node:assert/strict");
const http = require("node:http");
const { createSkillLibrary } = require("../electron/skill-library.cjs");

test("Skill 管理仅转发受限动作及名称，携带后端认证", async () => {
  const calls = [];
  const server = http.createServer(async (request, response) => {
    response.setHeader("Connection", "close");
    const chunks = []; for await (const chunk of request) chunks.push(chunk);
    calls.push({ url: request.url, body: JSON.parse(Buffer.concat(chunks)), auth: request.headers.authorization });
    response.setHeader("Content-Type", "application/json"); response.end('{"ok":true}');
  });
  await new Promise(resolve => server.listen(0, "127.0.0.1", resolve));
  const request = createSkillLibrary(async () => ({ chatPort: server.address().port, token: "qa-skill-token" }));
  try {
    for (const action of ["enable", "disable", "remove"]) await request(action, { name: "qa-skill" });
    assert.deepEqual(calls.map(c => c.url), ["/api/chat/skills/enable", "/api/chat/skills/disable", "/api/chat/skills/remove"]);
    assert.ok(calls.every(c => c.auth === "Bearer qa-skill-token" && c.body.name === "qa-skill"));
    await assert.rejects(request("remove", { name: "../outside" }), /参数错误/);
    await assert.rejects(request("disable", { name: "qa-skill", path: "D:/outside" }), /参数错误/);
    await assert.rejects(request("list", { name: "qa-skill" }), /参数错误/);
    await assert.rejects(request("execute", { name: "qa-skill" }), /不支持/);
    assert.equal(calls.length, 3);
  } finally { server.closeAllConnections(); await new Promise(resolve => server.close(resolve)); }
});
