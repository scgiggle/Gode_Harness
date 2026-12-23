const { test } = require("node:test");
const assert = require("node:assert/strict");
const { createCatalogProblemResolver } = require("../electron/leetcode-catalog-identities.cjs");

test("本地题库保留重名候选，精确匹配中文和英文，不做模糊猜测", async t => {
  let pages = 0;
  t.mock.method(global, "fetch", async url => {
    assert.ok(url.startsWith("http://127.0.0.1:12345/api/catalog/"));
    if (url.endsWith("status")) return Response.json({ service: "gode-catalog", saved: 3, updatedAt: "v1" });
    pages++;
    return Response.json({ total: 3, updatedAt: "v1", problems: [
      { slug: "3sum", title: "三数之和", english: "3Sum" },
      { slug: "lcr-3sum", title: "三数之和", english: "Other Three Sum" },
      { slug: "two-sum", title: "两数之和", english: "Two Sum" },
    ] });
  });
  const resolve = createCatalogProblemResolver(async () => ({ catalogPort: 12345 }));
  const result = await resolve(["三数之和", "Two Sum", "两数", "不存在"]);
  assert.deepEqual(result.get("三数之和"), ["3sum", "lcr-3sum"]);
  assert.deepEqual(result.get("Two Sum"), ["two-sum"]);
  assert.equal(result.has("两数"), false);
  await resolve(["两数之和"]); assert.equal(pages, 1, "同版题库复用索引");
});

test("题库版本中途变化或取消时不返回不完整索引", async t => {
  t.mock.method(global, "fetch", async url => url.endsWith("status")
    ? Response.json({ service: "gode-catalog", saved: 1, updatedAt: "v1" })
    : Response.json({ total: 1, updatedAt: "v2", problems: [{ slug: "two-sum", title: "两数之和" }] }));
  const resolve = createCatalogProblemResolver(async () => ({ catalogPort: 12345 }));
  await assert.rejects(resolve(["两数之和"]), /更新/);
  const abort = new AbortController(); abort.abort();
  await assert.rejects(resolve(["两数之和"], abort.signal), { name: "AbortError" });
});
