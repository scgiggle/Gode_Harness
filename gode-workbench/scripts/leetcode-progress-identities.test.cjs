const { test } = require("node:test");
const assert = require("node:assert/strict");
const { createRecentProblemProgressResolver } = require("../electron/leetcode-progress-identities.cjs");
const item = (title, accepted = true) => ({ title, accepted });

test("唯一精确题名不访问力扣，重名候选读取官方状态并复用已读结果", async () => {
  let requests = 0;
  const resolve = createRecentProblemProgressResolver({
    resolveTitles: async () => new Map([["唯一题名", ["unique"]], ["重名题", ["first", "second"]]]),
    beforeRequest: async () => {}, request: async body => {
      requests++; assert.deepEqual(body.variables, { slug0: "first", slug1: "second" });
      assert.ok(!body.query.includes("submissionDetail"));
      assert.ok(!body.query.includes("code"));
      return { data: { q0: { titleSlug: "first", status: null }, q1: { titleSlug: "second", status: "ac" } } };
    },
  });
  assert.deepEqual([...(await resolve([item("唯一题名"), item("重名题", false)]))], [["unique", "ac"], ["second", "ac"]]);
  assert.equal((await resolve([item("重名题")])).get("second"), "ac");
  assert.equal(requests, 1);
});

test("多个同名候选都有官方记录时全部使用官方状态，不把失败写给猜测的题目", async () => {
  const resolve = createRecentProblemProgressResolver({ resolveTitles: async () => new Map([["重名题", ["first", "second"]]]),
    beforeRequest: async () => {}, request: async () => ({ data: {
      q0: { titleSlug: "first", status: "ac" }, q1: { titleSlug: "second", status: "TRIED" },
    } }) });
  assert.deepEqual([...(await resolve([item("重名题", false)]))], [["first", "ac"], ["second", "notac"]]);
});

test("缺失题名、候选都无状态、串位或未知状态不推进检查点", async () => {
  for (const data of [
    { q0: { titleSlug: "first", status: null }, q1: { titleSlug: "second", status: null } },
    { q0: { titleSlug: "unrelated", status: "ac" } },
    { q0: { titleSlug: "first", status: "new-status" } },
  ]) {
    const resolve = createRecentProblemProgressResolver({ resolveTitles: async () => new Map([["重名题", ["first", "second"]]]),
      beforeRequest: async () => {}, request: async () => ({ data }) });
    await assert.rejects(resolve([item("重名题")]), error => error.fullSyncRequired === true);
  }
  const resolve = createRecentProblemProgressResolver({ resolveTitles: async () => new Map(),
    beforeRequest: async () => assert.fail("must not request") });
  await assert.rejects(resolve([item("unknown")]), /未收录/);
});

test("批量状态查询有界、错误立即停止、取消不能发布结果", async () => {
  let calls = 0;
  const slugs = Array.from({ length: 43 }, (_, i) => "problem-" + i);
  const resolve = createRecentProblemProgressResolver({ resolveTitles: async () => new Map([["重名题", slugs]]),
    beforeRequest: async () => {}, request: async body => {
      calls++; assert.ok(Object.keys(body.variables).length <= 20);
      return { data: Object.fromEntries(Object.values(body.variables).map((slug, i) => ["q" + i, { titleSlug: slug, status: "ac" }])) };
    } });
  assert.equal((await resolve([item("重名题")])).size, 43); assert.equal(calls, 3);
  let limitedCalls = 0;
  const limited = createRecentProblemProgressResolver({ resolveTitles: async () => new Map([["重名题", slugs]]),
    beforeRequest: async () => {}, request: async () => { limitedCalls++; throw Object.assign(new Error("limited"), { status: 429 }); } });
  await assert.rejects(limited([item("重名题")]), { status: 429 }); assert.equal(limitedCalls, 1);
  const abort = new AbortController();
  const cancelled = createRecentProblemProgressResolver({ signal: abort.signal,
    resolveTitles: async () => { abort.abort(); return new Map([["唯一题名", ["unique"]]]); } });
  await assert.rejects(cancelled([item("唯一题名")]), { name: "AbortError" });
});
