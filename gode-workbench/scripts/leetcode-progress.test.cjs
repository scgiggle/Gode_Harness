const { test } = require("node:test");
const assert = require("node:assert/strict");
const { collectRecentProgress } = require("../electron/leetcode-progress.cjs");

const now = Math.floor(Date.now() / 1000);
const since = new Date((now - 3600) * 1000).toISOString();
const row = (id, slug, status = 10, timestamp = now - id) => ({
  id, title_slug: slug, status, timestamp,
});

test("最近提交按页向前读取，到达重叠边界即停止，通过优先", async () => {
  const calls = [], counts = [];
  const result = await collectRecentProgress({
    since,
    onPage: count => counts.push(count),
    async requestPage(params) {
      calls.push(params);
      if (!params.offset) return {
        submissions_dump: [row(1, "two-sum", 11), row(2, "two-sum"), row(3, "add-two-numbers", 20)],
        has_next: true, last_key: "cursor+/=",
      };
      return { submissions_dump: [row(3, "add-two-numbers", 20), row(4, "old", 10, now - 7200)], has_next: true };
    },
  });
  assert.deepEqual([...result], [["two-sum", "ac"], ["add-two-numbers", "notac"]]);
  assert.deepEqual(calls, [{ offset: 0, lastKey: "", limit: 100 }, { offset: 3, lastKey: "cursor+/=", limit: 100 }]);
  assert.deepEqual(counts, [3, 4]);
});

test("同秒边界和延迟结果包含在重叠范围内；空历史可以完成", async () => {
  const result = await collectRecentProgress({ since, requestPage: async () => ({
    submissions_dump: [row(1, "boundary", 10, now - 3600), row(2, "overlap", 11, now - 3700)], has_next: false,
  }) });
  assert.equal(result.size, 2);
  assert.equal((await collectRecentProgress({ since, requestPage: async () => ({ submissions_dump: [], has_next: false }) })).size, 0);
});

test("缺失题目标识只补查边界内的记录，已有标识与旧记录不增加查询", async () => {
  const calls = [];
  const result = await collectRecentProgress({ since,
    requestPage: async () => ({ submissions_dump: [row(1, undefined), row(2, "", 11),
      row(3, "known"), row(4, undefined, 10, now - 7200)], has_next: true }),
    resolveProblemProgress: async rows => { calls.push(rows.map(row => row.id)); return new Map([["resolved", "ac"]]); },
  });
  assert.deepEqual(calls, [["1", "2"]]);
  assert.deepEqual([...result], [["resolved", "ac"], ["known", "ac"]]);
});

test("补查失败或未能确认全部题目不能返回部分同步结果", async () => {
  for (const resolveProblemProgress of [async () => new Map(), async () => { throw new Error("lookup failed"); }]) {
    let notified = false;
    await assert.rejects(collectRecentProgress({ since, resolveProblemProgress,
      onPage() { notified = true; },
      requestPage: async () => ({ submissions_dump: [row(1, "known"), row(2, undefined)], has_next: false }),
    }), /无法确认|lookup failed/);
    assert.equal(notified, false);
  }
});

test("补查期间取消不能发布结果", async () => {
  const abort = new AbortController();
  await assert.rejects(collectRecentProgress({ since, signal: abort.signal,
    requestPage: async () => ({ submissions_dump: [row(1, undefined)], has_next: false }),
    resolveProblemProgress: async () => { abort.abort(); return new Map([["two-sum", "ac"]]); },
  }), { name: "AbortError" });
});

test("未判题和未知状态不能被误记为失败或推进检查点", async () => {
  for (const record of [row(1, "two-sum", 0), { ...row(1, "two-sum"), status: undefined, status_display: "Judging" }, row(1, "two-sum", 123)]) {
    await assert.rejects(collectRecentProgress({ since, requestPage: async () => ({ submissions_dump: [record], has_next: false }) }), /判题|无法识别/);
  }
});

test("分页异常、缺少 slug 和错误顺序明确失败，提示完整校准", async () => {
  for (const body of [
    { submissions_dump: [], has_next: true },
    { submissions_dump: [row(1, undefined)], has_next: false },
    { submissions_dump: [row(2, "two-sum"), row(1, "two-sum")], has_next: false },
    { submissions_dump: [row(1, "two-sum")], has_next: "true" },
  ]) await assert.rejects(collectRecentProgress({ since, requestPage: async () => body }), e => e.fullSyncRequired === true);
});

test("超过有界扫描或分页不前进，不会声称快速同步成功", async () => {
  let count = 0;
  await assert.rejects(collectRecentProgress({ since, requestPage: async () => ({
    submissions_dump: [row(++count, "two-sum")], has_next: true,
  }) }), /未覆盖全部/);
  assert.equal(count, 10);
  await assert.rejects(collectRecentProgress({ since, requestPage: async () => ({
    submissions_dump: [row(1, "two-sum")], has_next: true,
  }) }), /未前进/);
});

test("取消期间丢弃迟到的响应，不通知或返回部分结果", async () => {
  const controller = new AbortController();
  let notified = false;
  await assert.rejects(collectRecentProgress({ since, signal: controller.signal,
    onPage() { notified = true; },
    async requestPage() {
      controller.abort();
      return { submissions_dump: [row(1, "two-sum")], has_next: false };
    },
  }), { name: "AbortError" });
  assert.equal(notified, false);
});
