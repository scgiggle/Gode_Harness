const { test } = require("node:test");
const assert = require("node:assert/strict");
const { createLeetcodeSubmissions } = require("../electron/leetcode-submissions.cjs");

function fixture(examples = ["[2,7,11,15]\n9", "[3,2,4]\n6", "[3,3]\n6"], languages = ["java"]) {
  const identity = { slug: "alice", generation: 1 }, requests = [];
  const service = createLeetcodeSubmissions({
    accountSession: {
      cookies: { get: async () => [{ value: "test-csrf" }] },
      async fetch(url, options) {
        const body = options.body ? JSON.parse(options.body) : undefined;
        requests.push({ url, body });
        if (url.endsWith("/graphql/")) return Response.json({ data: { question: {
          questionId: "1", title: "Two Sum", titleSlug: "two-sum", sampleTestCase: "[2,7,11,15]\n9",
          exampleTestcaseList: examples, codeSnippets: languages.map(langSlug => ({ langSlug })),
        } } });
        if (url.includes("/interpret_solution/")) return Response.json({ interpret_id: "runcode_123.456" });
        if (url.includes("/submit/")) return Response.json({ submission_id: 123 });
        if (url.includes("/check/")) return Response.json({ state: "SUCCESS", status_code: 10, code_answer: ["[1,2]"], expected_code_answer: ["[1,2]"] });
        throw new Error("Unexpected route: " + url);
      },
    },
    currentAccount: () => identity,
    verifyAccount: async () => identity,
  });
  const params = { slug: "two-sum", language: "java", code: "class Solution {}" };
  return { service, requests, params };
}

test("所选用例 1、2、3 分别使用官方输入，结果保留运行时的用例编号", async () => {
  for (const [caseIndex, expected] of ["[2,7,11,15]\n9", "[3,2,4]\n6", "[3,3]\n6"].entries()) {
    const f = fixture();
    const ticket = await f.service.request("run", { ...f.params, caseIndex });
    const post = f.requests.find(r => r.url.includes("/interpret_solution/"));
    assert.equal(post.body.data_input, expected);
    assert.equal(ticket.caseIndex, caseIndex);
    const result = await f.service.request("check", { submissionId: ticket.submissionId, kind: "run" });
    assert.equal(result.result.input, expected);
    assert.equal(result.caseIndex, caseIndex);
  }
});

test("运行与提交原样使用当前题目支持的官方语言标识，不混淆 Python/Python3", async () => {
  const languages = ["cpp", "java", "python3", "python", "javascript", "typescript", "csharp", "c", "golang", "kotlin", "swift", "rust", "ruby", "php", "dart", "scala", "elixir", "erlang", "racket", "cangjie", "mysql", "mssql", "oraclesql", "postgresql", "pythondata", "bash", "future-lang"];
  for (const language of languages) for (const action of ["run", "submit"]) {
    const f = fixture(undefined, [language]);
    const code = `code for ${language}`;
    const ticket = await f.service.request(action, { ...f.params, language, code, ...(action === "run" ? { caseIndex: 0 } : {}) });
    assert.equal(f.requests.at(-1).body.lang, language);
    assert.equal(f.requests.at(-1).body.typed_code, code);
    assert.equal(ticket.language, language);
    f.service.dispose();
  }
});

test("非法语言在请求前拒绝；格式合法但当前题目不支持的语言不得运行或提交", async () => {
  for (const language of [null, undefined, "", "../java", "C++", "__proto__", "java\n", "a".repeat(51)]) {
    const f = fixture();
    await assert.rejects(f.service.request("submit", { ...f.params, language }), /语言/);
    assert.equal(f.requests.length, 0);
    f.service.dispose();
  }
  for (const action of ["run", "submit"]) {
    const f = fixture(undefined, ["mysql"]);
    await assert.rejects(f.service.request(action, { ...f.params, language: "cpp" }), /此题不支持/);
    assert.equal(f.requests.some(r => r.url.includes("/submit/") || r.url.includes("/interpret_solution/")), false);
    f.service.dispose();
  }
});

test("缺少所选用例时明确失败，不偷偷运行用例 1；旧接口只允许第一个用例回退", async () => {
  for (const examples of [[], undefined, ["[1,2]\n3"]]) {
    const f = fixture(examples === undefined ? null : examples);
    await assert.rejects(f.service.request("run", { ...f.params, caseIndex: 1 }), /未提供所选测试用例/);
    assert.equal(f.requests.some(r => r.url.includes("/interpret_solution/")), false);
  }
  const legacy = fixture(null);
  await legacy.service.request("run", { ...legacy.params, caseIndex: 0 });
  assert.equal(legacy.requests.at(-1).body.data_input, "[2,7,11,15]\n9");
});

test("无效用例编号在请求前拒绝，正式提交不发送测试输入", async () => {
  const f = fixture();
  for (const caseIndex of [-1, 0.5, "1", NaN]) {
    await assert.rejects(f.service.request("run", { ...f.params, caseIndex }), /编号无效/);
  }
  assert.equal(f.requests.length, 0);
  const ticket = await f.service.request("submit", f.params);
  assert.equal(ticket.kind, "submit");
  assert.equal(Object.hasOwn(ticket, "caseIndex"), false);
  assert.equal(Object.hasOwn(f.requests.at(-1).body, "data_input"), false);
});
