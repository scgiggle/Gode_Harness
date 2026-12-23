const { test } = require("node:test");
const assert = require("node:assert/strict");
const { createLeetcodeSubmissions } = require("../electron/leetcode-submissions.cjs");

function fixture() {
  let account = { slug: "alice", generation: 1 };
  const requests = [];
  let respond = (url) => url.includes("/graphql/")
    ? { data: { submissionDetail: { id: "123", code: 'class Solution {}', runtimePercentile: 35.92, memoryPercentile: 98.31 } } }
    : { submissions_dump: [{ id: 123, title: "两数之和", lang: "java", status_display: "Accepted", timestamp: "1700000000", runtime: "3 ms", memory: "42 MB" }], has_next: true, last_key: "next+/=" };
  const service = createLeetcodeSubmissions({
    accountSession: {
      cookies: { get: async () => [{ value: "private-csrf" }] },
      async fetch(url, options) {
        requests.push({ url, options });
        const value = await respond(url, options);
        return value instanceof Response ? value : Response.json(value);
      },
    },
    currentAccount: () => account,
    verifyAccount: async () => { if (!account) throw new Error("请先登录"); return account; },
  });
  return { service, requests, setAccount: value => { account = value; }, respond: callback => { respond = callback; } };
}

test("单题记录缺少 title_slug 时使用请求题目，分页不访问全题列表", async () => {
  const f = fixture();
  const first = await f.service.request("history", { accountSlug: "alice", slug: "two-sum" });
  assert.equal(first.rows[0].id, "123");
  assert.equal(first.rows[0].slug, "two-sum");
  assert.equal(first.rows[0].accepted, true);
  assert.equal(first.rows[0].timestamp, 1700000000);
  assert.equal(first.nextOffset, 1);
  assert.equal(first.hasMore, true);
  await f.service.request("history", { accountSlug: "alice", slug: "two-sum", offset: 20, lastKey: first.lastKey });
  assert.equal(new URL(f.requests[0].url).pathname, "/api/submissions/two-sum/");
  const url = new URL(f.requests[1].url);
  assert.equal(url.pathname, "/api/submissions/two-sum/");
  assert.equal(url.searchParams.get("offset"), "20");
  assert.equal(url.searchParams.get("limit"), "20");
  assert.equal(url.searchParams.get("lastkey"), "next+/=");
  assert.ok(!JSON.stringify(first).includes("private-csrf"));
  assert.equal(f.requests[0].options.method, "GET");
  f.service.dispose();
});

test("详情必须来自当前账号查询过的列表，保留代码原文", async () => {
  const f = fixture();
  const params = { accountSlug: "alice", submissionId: "123" };
  await assert.rejects(f.service.request("history-detail", params), /选择一条/);
  assert.equal(f.requests.length, 0);
  await f.service.request("history", { accountSlug: "alice", slug: "two-sum" });
  const detail = await f.service.request("history-detail", params);
  assert.equal(detail.code, "class Solution {}");
  assert.equal(detail.runtimePercentile, 35.92);
  assert.equal(detail.memoryPercentile, 98.31);
  const request = JSON.parse(f.requests.at(-1).options.body);
  assert.equal(request.variables.submissionId, "123");
  assert.ok(!JSON.stringify(detail).includes("private-csrf"));
  f.service.dispose();
});

test("拒绝路径注入、异常分页和其他账号的参数", async () => {
  const f = fixture();
  for (const params of [{ slug: undefined }, { slug: "" }, { slug: "../all" }, { offset: -1 }, { offset: 0.5 }, { lastKey: 42 }])
    await assert.rejects(f.service.request("history", { accountSlug: "alice", slug: "two-sum", ...params }), /参数错误/);
  await assert.rejects(f.service.request("history", { accountSlug: "bob" }), /账号已变化/);
  assert.equal(f.requests.length, 0);
  f.service.dispose();
});

test("账号切换、退出及同账号重新登录，清除详情授权", async () => {
  const f = fixture();
  await f.service.request("history", { accountSlug: "alice", slug: "two-sum" });
  f.setAccount({ slug: "bob", generation: 2 });
  await assert.rejects(f.service.request("history-detail", { accountSlug: "alice", submissionId: "123" }), /账号已变化/);
  await assert.rejects(f.service.request("history-detail", { accountSlug: "bob", submissionId: "123" }), /选择一条/);
  f.setAccount({ slug: "alice", generation: 3 });
  await assert.rejects(f.service.request("history-detail", { accountSlug: "alice", submissionId: "123" }), /选择一条/);
  await f.service.request("history", { accountSlug: "alice", slug: "two-sum" });
  f.service.cancel();
  await assert.rejects(f.service.request("history-detail", { accountSlug: "alice", submissionId: "123" }), /选择一条/);
  f.setAccount(null);
  await assert.rejects(f.service.request("history", { accountSlug: "alice", slug: "two-sum" }), /登录/);
  f.service.dispose();
});

test("账号在请求期间变化，丢弃迟到数据", async () => {
  const f = fixture();
  f.respond(async () => {
    f.setAccount({ slug: "bob", generation: 2 });
    return { submissions_dump: [], has_next: false };
  });
  await assert.rejects(f.service.request("history", { accountSlug: "alice", slug: "two-sum" }), /账号已变化/);
  f.service.dispose();
});

test("403、429、无效 JSON 不伪装成空历史；限流后不继续请求", async () => {
  for (const status of [403, 429, 200]) {
    const f = fixture();
    f.respond(() => new Response("challenge", { status }));
    await assert.rejects(f.service.request("history", { accountSlug: "alice", slug: "two-sum" }), status === 429 ? /频繁/ : status === 403 ? /拒绝/ : /非 JSON/);
    if (status === 429) {
      await assert.rejects(f.service.request("history", { accountSlug: "alice", slug: "two-sum" }), /频繁/);
      assert.equal(f.requests.length, 1);
    }
    f.service.dispose();
  }
});

test("末页、异常分页和题目串位校验", async () => {
  const f = fixture();
  f.respond(() => ({ submissions_dump: [], has_next: false }));
  assert.equal((await f.service.request("history", { accountSlug: "alice", slug: "two-sum" })).hasMore, false);
  f.respond(() => ({ submissions_dump: [], has_next: true }));
  await assert.rejects(f.service.request("history", { accountSlug: "alice", slug: "two-sum" }), /未返回记录/);
  f.respond(() => ({ submissions_dump: [{ id: 9, title_slug: "another" }], has_next: false }));
  await assert.rejects(f.service.request("history", { accountSlug: "alice", slug: "two-sum" }), /其他题目/);
  f.service.dispose();
});

test("详情错误可重试，重复点击不重复请求", async () => {
  const f = fixture();
  await f.service.request("history", { accountSlug: "alice", slug: "two-sum" });
  const params = { accountSlug: "alice", submissionId: "123" };
  f.respond(() => ({ errors: [{ message: "unavailable" }] }));
  await assert.rejects(f.service.request("history-detail", params), /暂未提供/);
  f.respond(async () => {
    await new Promise(resolve => setTimeout(resolve, 10));
    return { errors: [{ message: "statistics unavailable" }], data: { submissionDetail: { id: "123", code: "<script>raw text</script>", runtimePercentile: true } } };
  });
  const before = f.requests.length;
  const [a, b] = await Promise.all([f.service.request("history-detail", params), f.service.request("history-detail", params)]);
  assert.equal(a.code, "<script>raw text</script>");
  assert.equal(a.memoryPercentile, null);
  assert.equal(a.runtimePercentile, null);
  assert.deepEqual(a, b);
  assert.equal(f.requests.length, before + 1);
  f.service.dispose();
});

const bins = { merged_distribution: [
  { displayed_value: 3, min_value: 2, max_value: 4, percent: 60 },
  { displayed_value: 5, min_value: 4, max_value: 6, percent: 40 },
] };

async function failedDetail(status, data) {
  const f = fixture();
  try {
    f.respond(() => ({ submissions_dump: [{ id: 123, status_display: status }], has_next: false }));
    await f.service.request("history", { accountSlug: "alice", slug: "two-sum" });
    f.respond(url => {
      assert.ok(url.endsWith("/graphql/"), "历史详情不能查询临时 /check/ 判题接口");
      return { data: { submissionDetail: { id: "123", code: "class Solution {}", ...data } } };
    });
    const detail = await f.service.request("history-detail", { accountSlug: "alice", submissionId: "123" });
    const query = JSON.parse(f.requests.find(request => request.url.endsWith("/graphql/")).options.body).query;
    assert.match(query, /passedTestCaseCnt totalTestCaseCnt stdOutput/);
    for (const type of ["GeneralSubmissionNode", "ContestSubmissionNode"])
      assert.ok(query.includes(`... on ${type}`), `兼容官网的 ${type} 类型`);
    assert.match(query, /outputDetail \{ compileError runtimeError lastTestcase input codeOutput expectedOutput \}/);
    assert.equal(f.requests.length, 2, "只读取列表和持久化详情，不轮询判题状态");
    assert.ok(f.requests.every(request => !request.url.endsWith("/submit/")));
    return detail;
  } finally { f.service.dispose(); }
}

test("编译错误保留多行报错、行号和原始代码，不解析为 HTML", async () => {
  const error = 'Line 1: error: class, interface, enum, or record expected\n<script>class Solution</script>\n^';
  const detail = await failedDetail("Compile Error", { outputDetail: { compileError: error } });
  assert.equal(detail.accepted, false);
  assert.equal(detail.failure.compileError, error);
  assert.equal(detail.failure.runtimeError, null);
  assert.equal(detail.failure.input, null);
  assert.equal(detail.failure.output, null);
  assert.equal(detail.failure.truncated, false);
  assert.equal(detail.code, "class Solution {}");
});

test("运行错误返回异常堆栈、失败输入和打印输出", async () => {
  const error = "java.lang.ArrayIndexOutOfBoundsException: Index 3\n  at Solution.twoSum(Solution.java:7)";
  const detail = await failedDetail("Runtime Error", {
    outputDetail: { runtimeError: error, lastTestcase: "[2,7,11,15]\n9" }, stdOutput: "debug: i=3\n",
    passedTestCaseCnt: 0, totalTestCaseCnt: 63,
  });
  assert.equal(detail.failure.runtimeError, error);
  assert.equal(detail.failure.input, "[2,7,11,15]\n9");
  assert.equal(detail.failure.stdout, "debug: i=3\n");
  assert.equal(detail.failure.passedCases, 0);
  assert.equal(detail.failure.totalCases, 63);
});

test("答案错误保留实际输出和预期输出，区分空输出、零与缺失值", async () => {
  const detail = await failedDetail("Wrong Answer", {
    outputDetail: { lastTestcase: "[3,3]\n6", codeOutput: "", expectedOutput: "[0,1]" },
    stdOutput: 0, passedTestCaseCnt: 12, totalTestCaseCnt: 63,
  });
  assert.equal(detail.failure.output, "");
  assert.equal(detail.failure.expected, "[0,1]");
  assert.equal(detail.failure.stdout, "0");
  assert.equal(detail.failure.passedCases, 12);
  assert.equal(detail.failure.totalCases, 63);
  const zero = await failedDetail("Wrong Answer", { outputDetail: { codeOutput: 0, expectedOutput: false } });
  assert.equal(zero.failure.output, "0");
  assert.equal(zero.failure.expected, "false");
});

test("错误详情缺失或异常时仍返回代码，过长内容有截断提示", async () => {
  const missing = await failedDetail("Time Limit Exceeded", {
    outputDetail: { runtimeError: {} }, passedTestCaseCnt: -1, totalTestCaseCnt: null,
  });
  assert.equal(missing.failure.runtimeError, null);
  assert.equal(missing.failure.passedCases, null);
  assert.equal(missing.failure.totalCases, null);
  assert.equal(missing.code, "class Solution {}");
  const large = await failedDetail("Compile Error", { outputDetail: { compileError: "x".repeat(60000) } });
  assert.equal(large.failure.compileError.length, 50000);
  assert.equal(large.failure.truncated, true);
});

test("历史详情不依赖实时判题状态，部分字段失败保留代码且可重试", async () => {
  const f = fixture();
  try {
    f.respond(() => ({ submissions_dump: [{ id: 123, status_display: "Compile Error" }], has_next: false }));
    await f.service.request("history", { accountSlug: "alice", slug: "two-sum" });
    const params = { accountSlug: "alice", submissionId: "123" };
    f.respond(() => ({
      data: { submissionDetail: { id: "123", code: "class Solution {}", outputDetail: null } },
      errors: [{ message: "unavailable", path: ["submissionDetail", "outputDetail"] }],
    }));
    const detail = await f.service.request("history-detail", params);
    assert.equal(detail.code, "class Solution {}");
    assert.equal(detail.failure.compileError, null);
    assert.match(detail.failureNotice, /重试/);
    f.respond(() => ({ data: { submissionDetail: {
      id: "123", code: "class Solution {}", outputDetail: { compileError: "syntax error" }, stdOutput: ["a", "b"],
    } } }));
    const retried = await f.service.request("history-detail", params);
    assert.equal(retried.failure.compileError, "syntax error");
    assert.equal(retried.failure.stdout, "a\nb");
    assert.equal(retried.failureNotice, "");
  } finally { f.service.dispose(); }
});

test("读取历史详情期间账号变化，不能返回旧账号代码", async () => {
  const f = fixture();
  try {
    f.respond(() => ({ submissions_dump: [{ id: 123, status_display: "Runtime Error" }], has_next: false }));
    await f.service.request("history", { accountSlug: "alice", slug: "two-sum" });
    f.respond(() => {
      f.setAccount({ slug: "bob", generation: 2 });
      return { data: { submissionDetail: { id: "123", code: "private code", outputDetail: { runtimeError: "exception" } } } };
    });
    await assert.rejects(f.service.request("history-detail", { accountSlug: "alice", submissionId: "123" }), /账号已变化/);
  } finally { f.service.dispose(); }
});

test("历史分布仅查询已列出的通过记录，复用百分位并缓存，不提交代码", async () => {
  const f = fixture();
  const params = { accountSlug: "alice", submissionId: "123" };
  await assert.rejects(f.service.request("history-statistics", params), /已通过/);
  await f.service.request("history", { accountSlug: "alice", slug: "two-sum" });
  await f.service.request("history-detail", params);
  f.respond(() => bins);
  const before = f.requests.length;
  const [a, b] = await Promise.all([
    f.service.request("history-statistics", params),
    f.service.request("history-statistics", params),
  ]);
  assert.equal(f.requests.length, before + 2);
  assert.deepEqual(a, b);
  assert.equal(a.runtimePercentile, 35.92);
  assert.equal(a.runtimeDistribution.length, 2);
  assert.equal(a.memoryDistribution.length, 2);
  assert.equal(a.notice, "");
  assert.equal(a.accountSlug, "alice");
  assert.equal(a.submissionId, "123");
  assert.deepEqual(await f.service.request("history-statistics", params), a);
  assert.equal(f.requests.length, before + 2);
  assert.ok(f.requests.every(request => !request.url.endsWith("/submit/")));
  f.setAccount({ slug: "bob", generation: 2 });
  await assert.rejects(f.service.request("history-statistics", params), /账号已变化/);
  await assert.rejects(f.service.request("history-statistics", { ...params, accountSlug: "bob" }), /已通过/);
  f.service.dispose();
});

test("历史分布部分失败可重试，不影响详情，也不重新读取代码", async () => {
  const f = fixture();
  const params = { accountSlug: "alice", submissionId: "123" };
  await f.service.request("history", { accountSlug: "alice", slug: "two-sum" });
  const detail = await f.service.request("history-detail", params);
  f.respond(url => url.includes("memory_distribution") ? new Response("down", { status: 503 }) : bins);
  const partial = await f.service.request("history-statistics", params);
  assert.equal(partial.runtimeDistribution.length, 2);
  assert.equal(partial.memoryDistribution.length, 0);
  assert.ok(partial.notice);
  assert.equal(detail.code, "class Solution {}");
  f.respond(() => bins);
  const retried = await f.service.request("history-statistics", params);
  assert.equal(retried.notice, "");
  assert.equal(f.requests.filter(request => request.url.endsWith("/graphql/")).length, 1);
  f.service.dispose();
});

test("未通过记录不请求分布，退出时不能返回迟到的统计", async () => {
  const f = fixture();
  const params = { accountSlug: "alice", submissionId: "123" };
  f.respond(() => ({ submissions_dump: [{ id: 123, status_display: "Wrong Answer" }], has_next: false }));
  await f.service.request("history", { accountSlug: "alice", slug: "two-sum" });
  await assert.rejects(f.service.request("history-statistics", params), /已通过/);
  assert.equal(f.requests.length, 1);
  f.respond(() => ({ submissions_dump: [{ id: 123, status_display: "Accepted" }], has_next: false }));
  await f.service.request("history", { accountSlug: "alice", slug: "two-sum" });
  f.respond(() => { f.setAccount(null); return bins; });
  await assert.rejects(f.service.request("history-statistics", params), /账号已变化/);
  f.service.dispose();
});
