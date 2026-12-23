const { test } = require("node:test");
const assert = require("node:assert/strict");
const http = require("node:http");
const { randomUUID } = require("node:crypto");
const { createLearningClient } = require("../electron/learning/learning-client.cjs");
const { createLoopChat } = require("../electron/loop-chat.cjs");

test("记忆变更通知保留类型并绑定当前账号，不作为聊天消息展示", async () => {
  const requestId = randomUUID(), sessionId = randomUUID(), changes = [], frames = [];
  const server = http.createServer(async (request, response) => {
    for await (const _ of request) { /* consume request */ }
    response.writeHead(200, { "Content-Type": "application/x-ndjson", Connection: "close" });
    for (const event of [{ type: "started" }, { type: "learning-changed", kind: "memories", owner: "leetcode:other" },
      { type: "learning-changed" }, { type: "learning-changed", kind: "unknown" }, { type: "done", reason: "completed" }]) {
      response.write(JSON.stringify({ ...event, requestId }) + "\n");
    }
    response.end();
  });
  await new Promise(resolve => server.listen(0, "127.0.0.1", resolve));
  const loop = createLoopChat({ port: server.address().port, token: "qa_memory_token_abcdefghijklmnopqrstuvwxyz",
    learning: { capture: () => ({ owner: "leetcode:alice" }) }, onEvent: frame => frames.push(frame),
    onLearningChanged: event => changes.push(event) });
  try {
    await loop.request("send", { requestId, sessionId, text: "以后请用 Java 解答" });
    assert.deepEqual(changes, [{ kind: "memories", owner: "leetcode:alice" }, { kind: "mistakes", owner: "leetcode:alice" }]);
    assert.deepEqual(frames.map(frame => frame.type), ["started", "done"]);
  } finally { loop.dispose(); await new Promise(resolve => server.close(resolve)); }
});

test("推荐只读取本轮账号的指定题目进度，未登录不伪造未通过状态", async () => {
  let identity = { slug: "alice", generation: 1 };
  let calls = 0;
  const client = createLearningClient({ resolveConnection: async () => { throw new Error("must not contact backend"); },
    account: { learningIdentity: () => identity, practiceProgress: slugs => {
      calls++; assert.deepEqual(slugs, ["3sum"]);
      return { signedIn: true, complete: false, updatedAt: null, statuses: { "3sum": "ac" } };
    } } });
  const frame = { operation: "practice_progress", arguments: { problemSlugs: ["3sum"] } };
  const lease = client.capture();
  assert.equal((await client.execute(frame, lease)).statuses["3sum"], "ac");
  await assert.rejects(client.execute({ ...frame, arguments: { ...frame.arguments, owner: "bob" } }, lease), /列表错误/);
  await assert.rejects(client.execute({ ...frame, arguments: { problemSlugs: ["../private"] } }, lease), /列表错误/);
  const abort = new AbortController(); abort.abort();
  await assert.rejects(client.execute(frame, lease, abort.signal), { name: "AbortError" });
  identity = { slug: "bob", generation: 2 };
  await assert.rejects(client.execute(frame, lease), /账号已变化/);
  identity = null;
  assert.deepEqual(await client.execute(frame, client.capture()), { signedIn: false, complete: false, updatedAt: null, statuses: {} });
  assert.equal(calls, 1);
});

test("学习账号只从主进程获取，模型不能替换笔记所属账号", async () => {
  let owner = { slug: "alice", generation: 1 }; const calls = [], events = [];
  const client = createLearningClient({ resolveConnection: async () => { throw new Error("not used"); },
    account: { learningIdentity: () => owner, note: async (action, args) => { calls.push({ action, args }); return { status: "saved" }; } },
    onChange: event => events.push(event),
  });
  const lease = client.capture();
  await client.execute({ operation: "leetcode_notes", arguments: { action: "save", accountSlug: "bob", problemSlug: "two-sum", content: "复盘" } }, lease);
  assert.equal(calls[0].args.accountSlug, "alice"); assert.equal(events[0].owner, "leetcode:alice");
  owner = { slug: "alice", generation: 2 };
  await assert.rejects(client.execute({ operation: "leetcode_notes", arguments: { action: "list" } }, lease), /账号已变化/);
  owner = null; assert.deepEqual(client.capture(), { owner: "local" });
  await assert.rejects(client.execute({ operation: "leetcode_notes", arguments: { action: "list" } }, client.capture()), /先登录/);
  await assert.rejects(client.request("list", { owner: "leetcode:bob" }), /账号已变化/);
});

test("账号在笔记请求期间变化时丢弃迟到结果和刷新通知", async () => {
  let owner = { slug: "alice", generation: 1 }, release; const events = [];
  const client = createLearningClient({ resolveConnection: async () => {},
    account: { learningIdentity: () => owner, note: () => new Promise(resolve => { release = resolve; }) }, onChange: event => events.push(event) });
  const request = client.execute({ operation: "leetcode_notes", arguments: { action: "save" } }, client.capture());
  owner = { slug: "bob", generation: 2 }; release({ status: "saved" });
  await assert.rejects(request, /账号已变化/); assert.deepEqual(events, []);
});

for (const operation of ["leetcode_notes", "practice_progress"]) test(`Loop 桌面工具回传独立进行，不阻塞 NDJSON 读取：${operation}`, async () => {
  const requestId = randomUUID(), sessionId = randomUUID(), taskId = randomUUID();
  const token = "qa_learning_token_abcdefghijklmnopqrstuvwxyz", frames = []; let stream, forwarded, executed = 0;
  const server = http.createServer(async (request, response) => {
    response.setHeader("Connection", "close");
    const chunks = []; for await (const chunk of request) chunks.push(chunk);
    const body = JSON.parse(Buffer.concat(chunks)); assert.equal(request.headers.authorization, "Bearer " + token);
    if (request.url.endsWith("/turn")) {
      forwarded = body; stream = response; response.writeHead(200, { "Content-Type": "application/x-ndjson" });
      response.write(JSON.stringify({ type: "started", requestId }) + "\n");
      response.write(JSON.stringify({ type: "desktop-tool", requestId, taskId, sessionId, operation, arguments: { action: "list", problemSlug: "two-sum" } }) + "\n");
    } else {
      assert.ok(request.url.endsWith("/desktop-tool-result")); assert.equal(body.ok, true);
      assert.deepEqual(body.result, { rows: [{ content: "真实工具结果" }] });
      response.writeHead(200, { "Content-Type": "application/json" }); response.end('{"ok":true}');
      stream.end(JSON.stringify({ type: "done", requestId, reason: "completed", message: "" }) + "\n");
    }
  });
  await new Promise(resolve => server.listen(0, "127.0.0.1", resolve));
  const loop = createLoopChat({ port: server.address().port, token, onEvent: frame => frames.push(frame),
    learning: { capture: () => ({ owner: "leetcode:alice" }), execute: async frame => { assert.equal(frame.operation, operation); executed++; return { rows: [{ content: "真实工具结果" }] }; } } });
  try {
    const result = await loop.request("send", { requestId, sessionId, text: "读取笔记", learningOwner: "leetcode:bob" });
    assert.equal(result.completion.reason, "completed"); assert.equal(executed, 1);
    assert.equal(forwarded.learningOwner, "leetcode:alice"); assert.deepEqual(frames.map(frame => frame.type), ["started", "done"]);
    assert.ok(!JSON.stringify(frames).includes(token));
  } finally { loop.dispose(); await new Promise(resolve => server.close(resolve)); }
});

for (const mode of ["deadline", "user-cancel"]) test(`桌面工具取消继续回传真实结算：${mode}`, { timeout: 5000 }, async () => {
  const requestId = randomUUID(), sessionId = randomUUID(), taskId = randomUUID();
  const token = "qa_learning_token_abcdefghijklmnopqrstuvwxyz", frames = [];
  let stream, started; const ready = new Promise(resolve => { started = resolve; });
  let resultBody;
  const server = http.createServer(async (request, response) => {
    response.setHeader("Connection", "close");
    const chunks = []; for await (const chunk of request) chunks.push(chunk);
    const body = JSON.parse(Buffer.concat(chunks));
    if (request.url.endsWith("/turn")) {
      stream = response; response.writeHead(200, { "Content-Type": "application/x-ndjson" });
      response.write(JSON.stringify({ type: "desktop-tool", requestId, taskId, sessionId, operation: "leetcode_notes", arguments: { action: "save" } }) + "\n");
      if (mode === "deadline") response.write(JSON.stringify({ type: "desktop-tool-cancel", requestId, taskId, sessionId }) + "\n");
    } else if (request.url.endsWith("/cancel")) { response.writeHead(200); response.end("{}"); }
    else {
      resultBody = body; response.writeHead(200); response.end("{}");
      stream.end(JSON.stringify({ type: "done", requestId, reason: "cancelled" }) + "\n");
    }
  });
  await new Promise(resolve => server.listen(0, "127.0.0.1", resolve));
  const loop = createLoopChat({ port: server.address().port, token, onEvent: event => frames.push(event),
    learning: { capture: () => ({ owner: "leetcode:alice" }), execute: async (event, lease, signal) => {
      started(); await new Promise((resolve, reject) => signal.addEventListener("abort", () => {
        const error = new Error("保存结果未确认"); error.code = "TOOL_OUTCOME_UNKNOWN"; reject(error);
      }, { once: true }));
    } } });
  try {
    const sending = loop.request("send", { requestId, sessionId, text: "保存" });
    await Promise.race([ready, sending.then(() => { throw new Error("桌面工具尚未开始，请求已提前结束"); })]);
    if (mode === "user-cancel") await loop.request("cancel", { requestId });
    await sending;
    assert.equal(resultBody.ok, false); assert.equal(resultBody.errorCode, "TOOL_OUTCOME_UNKNOWN");
    assert.deepEqual(frames.map(frame => frame.type), ["done"]);
  } finally { loop.dispose(); server.closeAllConnections(); await new Promise(resolve => server.close(resolve)); }
});
