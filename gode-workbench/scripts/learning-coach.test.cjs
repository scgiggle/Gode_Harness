const { test } = require("node:test");
const assert = require("node:assert/strict");
const http = require("node:http");
const { createLearningClient } = require("../electron/learning/learning-client.cjs");

test("官方相似题只传题目标识与当前账号，错误归属不能发起请求", async () => {
  let forwarded;
  const server = http.createServer(async (request, response) => {
    response.setHeader("Connection", "close");
    const chunks = []; for await (const chunk of request) chunks.push(chunk);
    forwarded = JSON.parse(Buffer.concat(chunks));
    assert.equal(request.url, "/api/chat/learning/recommend");
    assert.equal(request.headers.authorization, "Bearer qa-token");
    response.setHeader("Content-Type", "application/json"); response.end(JSON.stringify({ problems: [] }));
  });
  await new Promise(resolve => server.listen(0, "127.0.0.1", resolve));
  const client = createLearningClient({ resolveConnection: async () => ({ chatPort: server.address().port, token: "qa-token" }),
    account: { learningIdentity: () => ({ slug: "alice", generation: 1 }) } });
  try {
    await assert.rejects(client.coach("recommend", { owner: "leetcode:bob" }), /账号已变化/);
    await client.coach("recommend", { owner: "leetcode:alice", problemSlug: "two-sum" });
    assert.deepEqual(forwarded, { owner: "leetcode:alice", problemSlug: "two-sum" });
    await assert.rejects(client.coach("unknown", { owner: "leetcode:alice" }), /不支持/);
  } finally { server.closeAllConnections(); await new Promise(resolve => server.close(resolve)); }
});

test("切换账号后，迟到的复盘和长期记忆不回到旧页面", async () => {
  let identity = { slug: "alice", generation: 1 }, release, arrived;
  const started = new Promise(resolve => { arrived = resolve; });
  const server = http.createServer(async (_request, response) => {
    response.setHeader("Connection", "close");
    await new Promise(resolve => { release = resolve; arrived(); });
    response.setHeader("Content-Type", "application/json"); response.end('{"memories":[]}');
  });
  await new Promise(resolve => server.listen(0, "127.0.0.1", resolve));
  const client = createLearningClient({ resolveConnection: async () => ({ chatPort: server.address().port, token: "qa-token" }),
    account: { learningIdentity: () => identity } });
  try {
    const result = client.coach("memories", { owner: "leetcode:alice" });
    await started; identity = { slug: "bob", generation: 2 }; release();
    await assert.rejects(result, /账号已变化/);
  } finally { release?.(); server.closeAllConnections(); await new Promise(resolve => server.close(resolve)); }
});
