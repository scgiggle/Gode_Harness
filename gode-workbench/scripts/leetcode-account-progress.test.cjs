const { test } = require("node:test");
const assert = require("node:assert/strict");
const { EventEmitter } = require("node:events");
const { createHash } = require("node:crypto");
const { mkdir, mkdtemp, writeFile, readFile, rm } = require("node:fs/promises");
const path = require("node:path");
const { setTimeout: delay } = require("node:timers/promises");
const { createLeetcodeAccount } = require("../electron/leetcode-account.cjs");

const timestamp = Math.floor(Date.now() / 1000);
function baseline(progress = [{ slug: "two-sum", status: "ac" }]) {
  return { version: 1, slug: "alice", updatedAt: new Date((timestamp - 3600) * 1000).toISOString(), progress };
}
const row = (id, slug, status = 10, time = timestamp - 60 - id) => ({ id, title_slug: slug, status, timestamp: time });

async function fixture(t, cache = baseline(), resolveProblemTitles) {
  const root = path.resolve(__dirname, "../node_modules/.cache");
  await mkdir(root, { recursive: true });
  const directory = await mkdtemp(path.join(root, "progress-test-"));
  const storageDir = path.join(directory, "progress");
  await mkdir(storageDir);
  const file = path.join(storageDir, createHash("sha256").update("alice").digest("hex") + ".json");
  if (cache) await writeFile(file, JSON.stringify(cache), "utf8");
  const cookies = new EventEmitter();
  cookies.get = async () => [{ value: "mock-private-cookie", domain: "leetcode.cn", path: "/" }];
  cookies.flushStore = async () => {};
  const requests = [];
  let current = null, accountSlug = "alice", recent = { submissions_dump: [], has_next: false }, callback;
  let clock = Date.now();
  t.mock.method(Date, "now", () => clock);
  const accountSession = {
    cookies,
    setPermissionRequestHandler() {}, setPermissionCheckHandler() {},
    clearStorageData: async () => {}, clearCache: async () => {},
    async fetch(url, options) {
      clock += 3100; // 模拟请求耗时，不在测试中实际等待分页节流。
      const query = options.body ? JSON.parse(options.body) : null;
      requests.push({ url, query });
      if (callback) {
        const result = await callback(url, options, query);
        if (result !== undefined) return result instanceof Response ? result : Response.json(result);
      }
      if (query?.query?.includes("userStatus")) return Response.json({ data: { userStatus: {
        isSignedIn: true, userSlug: accountSlug, username: accountSlug,
      } } });
      if (query?.query?.includes("problemsetQuestionList")) return Response.json({ data: { problemsetQuestionList: {
        total: 2, questions: [{ titleSlug: "two-sum", status: "AC" }, { titleSlug: "add-two-numbers", status: "TRIED" }],
      } } });
      if (url.includes("/api/submissions/?")) return Response.json(recent);
      if (query?.query?.includes("submissionQuestion")) return Response.json({ data: { question: {
        questionId: "1", title: "Two Sum", titleSlug: "two-sum", codeSnippets: [{ langSlug: "java" }],
      } } });
      if (url.includes("/submit/")) return Response.json({ submission_id: requests.length });
      if (url.includes("/check/")) return Response.json({ state: "SUCCESS", status_code: 11 });
      throw new Error("Unexpected mocked request");
    },
  };
  const service = createLeetcodeAccount({ session: { fromPartition: () => accountSession }, storageDir,
    resolveProblemTitles,
    getParent: () => undefined, onChange: state => { current = state; },
  });
  t.after(async () => {
    service.dispose();
    // 只清理本次 mkdtemp 创建的隔离目录，不接触用户目录。
    assert.ok(directory.startsWith(root + path.sep) && path.basename(directory).startsWith("progress-test-"));
    await rm(directory, { recursive: true, force: true });
  });
  await service.request("status");
  return {
    service, requests, file, storageDir,
    get state() { return current; },
    recent(body) { recent = body; },
    respond(fn) { callback = fn; },
    account(slug) { accountSlug = slug; },
    async sync(action = "sync") {
      const start = await service.request(action);
      const deadline = performance.now() + 4000;
      while (current.syncing && performance.now() < deadline) await delay(5);
      assert.equal(current.syncing, false, "同步应终结");
      return { start, end: current };
    },
    async stored() { return JSON.parse(await readFile(file, "utf8")); },
  };
}

test("首次完整同步建立快照；此后的默认同步只访问最近提交", async t => {
  const f = await fixture(t, null);
  const first = await f.sync();
  assert.equal(first.start.syncMode, "full");
  assert.equal(first.end.error, "");
  const stored = await f.stored();
  assert.ok(stored.fullUpdatedAt && stored.recentSince);
  assert.equal(f.requests.some(r => r.url.includes("/api/submissions/?")), false);
  const start = f.requests.length;
  await f.sync();
  assert.equal(f.requests.slice(start).some(r => r.query?.query.includes("problemsetQuestionList")), false);
  assert.equal(f.requests.slice(start).some(r => r.url.includes("/api/submissions/?")), true);
});

test("推荐读取缓存快照只返回候选状态，不查询网络或泄露其他题目进度", async t => {
  const f = await fixture(t, baseline([{ slug: "two-sum", status: "ac" }, { slug: "private-other", status: "notac" }]));
  const requests = f.requests.length;
  const snapshot = f.service.practiceProgress(["two-sum", "3sum"]);
  assert.equal(snapshot.signedIn, true); assert.equal(snapshot.complete, true);
  assert.deepEqual(snapshot.statuses, { "two-sum": "ac" });
  assert.equal(snapshot.updatedAt, baseline().updatedAt);
  assert.equal(f.requests.length, requests);
  assert.ok(!JSON.stringify(snapshot).includes("mock-private-cookie"));
});

test("推荐在尚未完整同步时明确返回不完整，不触发全量同步", async t => {
  const f = await fixture(t, null);
  const requests = f.requests.length;
  assert.deepEqual(f.service.practiceProgress(["two-sum"]), { signedIn: true, complete: false, updatedAt: null, statuses: {} });
  assert.equal(f.requests.length, requests);
});

test("兼容旧快照，最近失败不降级已通过，新题只更新涉及项并持久化", async t => {
  const f = await fixture(t);
  f.recent({ submissions_dump: [row(1, "two-sum", 11), row(2, "new-problem", 10), row(3, "attempt", 20)], has_next: false });
  const { start, end } = await f.sync();
  assert.equal(start.syncMode, "recent");
  assert.equal(end.error, "");
  assert.deepEqual(end.progress, [{ slug: "two-sum", status: "ac" }, { slug: "new-problem", status: "ac" }, { slug: "attempt", status: "notac" }]);
  assert.deepEqual((await f.stored()).progress, end.progress);
  assert.equal((await f.stored()).fullUpdatedAt, baseline().updatedAt);
  assert.ok((await f.stored()).recentSince);
  assert.ok(!JSON.stringify(end).includes("mock-private-cookie"));
});

test("全站列表缺少 slug 时使用题库，重名候选只查询官方状态，不查询详情", async t => {
  const f = await fixture(t, baseline(), async () => new Map([["唯一题名", ["new-problem"]], ["重名题", ["other-same-title", "attempt"]]]));
  f.recent({ submissions_dump: [{ id: 11, title: "唯一题名", status: 10, timestamp: timestamp - 30 },
    { id: 12, title: "重名题", title_slug: "", status: 11, timestamp: timestamp - 60 }], has_next: false });
  f.respond((_url, _options, query) => {
    if (query?.query.includes("workbenchRecentProblemStatuses")) return { data: {
      q0: { titleSlug: "other-same-title", status: null }, q1: { titleSlug: "attempt", status: "notac" },
    } };
  });
  const start = f.requests.length;
  const { end } = await f.sync();
  assert.equal(end.error, ""); assert.equal(end.fullSyncRequired, false);
  assert.deepEqual(end.progress, [{ slug: "two-sum", status: "ac" }, { slug: "new-problem", status: "ac" }, { slug: "attempt", status: "notac" }]);
  assert.ok((await f.stored()).recentSince);
  assert.equal(f.requests.slice(start).some(r => r.query?.query.includes("problemsetQuestionList")), false);
  assert.equal(f.requests.slice(start).some(r => r.query?.query.includes("submissionDetail")), false);
});

test("补查题目失败不改变已保存进度与同步检查点", async t => {
  const f = await fixture(t, baseline(), async () => new Map([["重名题", ["first", "second"]]]));
  f.recent({ submissions_dump: [{ ...row(1, undefined), title: "重名题" }], has_next: false });
  f.respond((_url, _options, query) => query?.query.includes("workbenchRecentProblemStatuses") ? { data: {
    q0: { titleSlug: "first", status: null }, q1: { titleSlug: "second", status: null },
  } } : undefined);
  assert.match((await f.sync()).end.error, /确认/);
  assert.deepEqual(await f.stored(), baseline());
});

test("GraphQL HTTP 200 的限流错误会暂停同步，不继续查询或推进检查点", async t => {
  const f = await fixture(t, baseline(), async () => new Map([["重名题", ["first", "second"]]]));
  f.recent({ submissions_dump: [{ ...row(1, undefined), title: "重名题" }], has_next: false });
  f.respond((_url, _options, query) => query?.query?.includes("workbenchRecentProblemStatuses")
    ? { errors: [{ message: "🐸☕超出访问限制，请稍后再试" }], data: { q0: null } } : undefined);
  assert.match((await f.sync()).end.error, /限流/);
  assert.ok(f.state.cooldownUntil >= Date.now() + 59000);
  const count = f.requests.length;
  await assert.rejects(f.service.request("sync"), /冷却/);
  assert.equal(f.requests.length, count);
  assert.deepEqual(await f.stored(), baseline());
});

test("分页中断保留旧快照与检查点，不提交第一页面的部分结果", async t => {
  const f = await fixture(t);
  f.respond(url => {
    if (!url.includes("/api/submissions/?")) return;
    const offset = new URL(url).searchParams.get("offset");
    if (offset === "0") return { submissions_dump: [row(1, "new-problem")], has_next: true, last_key: "key" };
    return new Response("unavailable", { status: 500 });
  });
  const { end } = await f.sync();
  assert.match(end.error, /500/);
  assert.deepEqual(await f.stored(), baseline());
  assert.deepEqual(end.progress, baseline().progress);
});

test("快照落盘失败时，进度与同步检查点均不前进", async t => {
  const f = await fixture(t);
  // 让临时写入目标成为目录，模拟不可写，避免依赖操作系统权限模型。
  await mkdir(f.file + ".tmp");
  f.recent({ submissions_dump: [row(1, "new-problem")], has_next: false });
  const { end } = await f.sync();
  assert.ok(end.error);
  assert.deepEqual(await f.stored(), baseline());
  assert.deepEqual(end.progress, baseline().progress);
  assert.equal(end.updatedAt, baseline().updatedAt);
});

test("判题中不推进检查点；扫描超过上限提示完整校准", async t => {
  const f = await fixture(t);
  f.recent({ submissions_dump: [row(1, "new-problem", 0)], has_next: false });
  assert.match((await f.sync()).end.error, /仍在判题/);
  assert.deepEqual(await f.stored(), baseline());
  let id = 0;
  f.respond(url => url.includes("/api/submissions/?")
    ? { submissions_dump: [row(++id, "new-problem")], has_next: true } : undefined);
  const { end } = await f.sync();
  assert.equal(end.fullSyncRequired, true);
  assert.deepEqual(await f.stored(), baseline());
  f.respond(() => undefined);
  const full = await f.sync("sync-full");
  assert.equal(full.start.syncMode, "full");
  assert.equal(full.end.fullSyncRequired, false);
  assert.equal(full.end.error, "");
});

test("完整同步保留断点；快速同步不会覆盖续读计数", async t => {
  const f = await fixture(t);
  const pending = { version: 1, slug: "alice", startedAt: new Date().toISOString(), total: 2,
    seen: ["two-sum"], progress: [{ slug: "two-sum", status: "ac" }] };
  const pendingFile = f.file.replace(/\.json$/, ".pending.json");
  await writeFile(pendingFile, JSON.stringify(pending), "utf8");
  // 重读登录态后才能加载启动前的断点；用现有完整流程先产生一次分页中断。
  f.respond((_url, _options, query) => {
    if (query?.query?.includes("problemsetQuestionList")) return new Response("busy", { status: 500 });
  });
  const paused = await f.sync("sync-full");
  assert.equal(paused.end.resumeAvailable, true);
  assert.equal(paused.end.fetched, 1);
  f.respond(() => undefined);
  const quick = await f.sync();
  assert.equal(quick.end.error, "");
  assert.equal(quick.end.fetched, 1);
  assert.equal(quick.end.total, 2);
  assert.equal(quick.end.resumeAvailable, true);
  f.respond((_url, _options, query) => {
    if (query?.query?.includes("problemsetQuestionList")) {
      assert.equal(query.variables.skip, 1);
      return { data: { problemsetQuestionList: { total: 2, questions: [{ titleSlug: "add-two-numbers", status: "TRIED" }] } } };
    }
  });
  const full = await f.sync("sync-full");
  assert.equal(full.end.error, "");
  assert.equal(full.end.resumeAvailable, false);
  await assert.rejects(readFile(pendingFile), { code: "ENOENT" });
});

test("账号改变或退出时不写入迟到的最近提交", async t => {
  const f = await fixture(t);
  f.respond(url => {
    if (!url.includes("/api/submissions/?")) return;
    f.account("bob");
    return { submissions_dump: [row(1, "new-problem")], has_next: false };
  });
  assert.match((await f.sync()).end.error, /账号已变化/);
  assert.deepEqual(await f.stored(), baseline());
  await f.service.request("status");
  let release;
  const held = new Promise(resolve => { release = resolve; });
  // 换回原账号并验证，构造一次请求期间退出。
  f.account("alice");
  await f.service.request("confirm-login");
  let received;
  const started = new Promise(resolve => { received = resolve; });
  f.respond(async url => {
    if (!url.includes("/api/submissions/?")) return;
    received();
    await held;
    return { submissions_dump: [row(1, "new-problem")], has_next: false };
  });
  await f.service.request("sync");
  await started;
  await f.service.request("logout");
  release();
  await delay(20);
  assert.equal(f.state.user, null);
  assert.deepEqual(await f.stored(), baseline());
});

for (const status of [403, 429]) test(`${status} 暂停快速同步，遵循 Retry-After 且不覆盖已有状态`, async t => {
  const f = await fixture(t);
  f.respond(url => url.includes("/api/submissions/?") ? new Response("blocked", { status, headers: { "Retry-After": "300" } }) : undefined);
  const { end } = await f.sync();
  assert.ok(end.cooldownUntil >= Date.now() + 290000);
  const count = f.requests.length;
  await assert.rejects(f.service.request("sync"), /冷却/);
  assert.equal(f.requests.length, count);
  assert.deepEqual(await f.stored(), baseline());
});

test("本地失败缓存不覆盖快速同步发现的通过，后续本地失败也不能降级", async t => {
  const f = await fixture(t, baseline([]));
  async function failSubmission() {
    const ticket = await f.service.submission("submit", { slug: "two-sum", language: "java", code: "class Solution {}" });
    await f.service.submission("check", { submissionId: ticket.submissionId });
  }
  await failSubmission();
  assert.equal(f.state.progress[0].status, "notac");
  f.recent({ submissions_dump: [row(1, "two-sum")], has_next: false });
  await f.sync();
  assert.equal(f.state.progress[0].status, "ac");
  await failSubmission();
  assert.equal(f.state.progress[0].status, "ac");
  assert.equal((await f.stored()).progress[0].status, "ac");
});
