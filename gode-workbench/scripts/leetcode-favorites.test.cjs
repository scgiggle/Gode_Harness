const { test } = require("node:test");
const assert = require("node:assert/strict");
const { createLeetcodeFavorites } = require("../electron/leetcode-favorites.cjs");

const params = { accountSlug: "alice" };
function fixture() {
  let owner = { slug: "alice", generation: 1 }, csrf = "private-csrf", handler;
  const requests = [], rows = new Map([["alice", new Set(["two-sum"])], ["bob", new Set(["group-anagrams"])]]);
  let defaultExists = true;
  const service = createLeetcodeFavorites({
    currentAccount: () => owner,
    verifyAccount: async () => { if (!owner) throw new Error("请先登录力扣"); return { ...owner }; },
    confirmAccount: async () => {},
    accountSession: {
      cookies: { get: async () => csrf ? [{ value: csrf }] : [] },
      fetch: async (url, options) => {
        const body = JSON.parse(options.body); requests.push({ ...body, url, options });
        if (handler) { const value = await handler(body); if (value) return value; }
        const { query, variables: v } = body;
        const slugs = rows.get(owner.slug) || new Set();
        if (query.includes("workbenchFavoriteLists")) return Response.json({ data: { myCreatedFavoriteList: {
          favorites: [{ slug: "custom", isDefaultList: false }, ...(defaultExists ? [{ slug: "default-" + owner.slug, name: "收藏夹", isDefaultList: true }] : [])], hasMore: false, totalLength: defaultExists ? 2 : 1,
        } } });
        if (query.includes("workbenchFavoriteQuestions")) return Response.json({ data: { favoriteQuestionList: {
          questions: [...slugs].slice(v.skip, v.skip + 100).map(titleSlug => ({ titleSlug })),
          totalLength: slugs.size, hasMore: v.skip + 100 < slugs.size,
        } } });
        const add = query.includes("workbenchFavoriteAdd");
        if (add) { slugs.add(v.questionSlug); defaultExists = true; } else slugs.delete(v.questionSlug);
        rows.set(owner.slug, slugs);
        return Response.json({ data: { [add ? "addQuestionToDefaultFavoriteV2" : "removeQuestionFromFavoriteV2"]: { ok: true, error: "" } } });
      },
    },
  });
  return { service, requests, rows, owner: value => { owner = value; }, csrf: value => { csrf = value; },
    defaultExists: value => { defaultExists = value; }, respond: value => { handler = value; },
    list: (accountSlug = "alice") => service.request("list", { accountSlug }) };
}

test("读取默认收藏夹并完整分页，忽略自定义题单，不泄露 Cookie", async () => {
  const f = fixture();
  f.rows.set("alice", new Set(Array.from({ length: 205 }, (_, i) => "problem-" + i)));
  const result = await f.list();
  assert.equal(result.slugs.length, 205); assert.equal(result.accountSlug, "alice");
  assert.deepEqual(f.requests.slice(1).map(r => r.variables.skip), [0, 100, 200]);
  assert.ok(f.requests.slice(1).every(r => r.variables.slug === "default-alice"));
  assert.ok(!JSON.stringify(result).includes("private-csrf"));
  assert.ok(f.requests.every(r => !r.query.startsWith("mutation")));
  f.service.dispose();
});

test("收藏和取消在云端确认后返回，取消仅作用于默认收藏夹", async () => {
  const f = fixture(); await f.list();
  const added = await f.service.request("set", { ...params, problemSlug: "group-anagrams", favorited: true });
  assert.deepEqual(new Set(added.slugs), new Set(["two-sum", "group-anagrams"]));
  const removed = await f.service.request("set", { ...params, problemSlug: "two-sum", favorited: false });
  assert.deepEqual(removed.slugs, ["group-anagrams"]);
  const mutations = f.requests.filter(r => r.query.startsWith("mutation"));
  assert.equal(mutations.length, 2);
  assert.deepEqual(mutations[0].variables, { questionSlug: "group-anagrams" });
  assert.deepEqual(mutations[1].variables, { favoriteSlug: "default-alice", questionSlug: "two-sum" });
  assert.equal(mutations[0].options.headers["x-csrftoken"], "private-csrf");
  f.service.dispose();
});

test("空账号首次收藏自动创建默认夹，随后取消能发现新标识", async () => {
  const f = fixture(); f.defaultExists(false); f.rows.set("alice", new Set());
  assert.deepEqual((await f.list()).slugs, []);
  assert.deepEqual((await f.service.request("set", { ...params, problemSlug: "two-sum", favorited: true })).slugs, ["two-sum"]);
  assert.deepEqual((await f.service.request("set", { ...params, problemSlug: "two-sum", favorited: false })).slugs, []);
  assert.equal(f.requests.at(-1).variables.favoriteSlug, "default-alice"); f.service.dispose();
});

test("账号隔离，旧账号参数和迟到响应均被拒绝", async () => {
  const f = fixture(); await f.list(); f.owner({ slug: "bob", generation: 2 });
  await assert.rejects(f.list(), /账号已变化/);
  assert.deepEqual((await f.list("bob")).slugs, ["group-anagrams"]);
  await assert.rejects(f.service.request("set", { ...params, problemSlug: "two-sum", favorited: false }), /账号已变化/);
  f.respond(() => { f.owner({ slug: "alice", generation: 3 }); return Response.json({ data: {} }); });
  await assert.rejects(f.list("bob"), /账号已变化/); f.service.dispose();
});

test("参数和 CSRF 验证失败时不发送写入", async () => {
  const f = fixture();
  for (const args of [{ problemSlug: "../two-sum", favorited: true }, { problemSlug: "two-sum", favorited: "true" }])
    await assert.rejects(f.service.request("set", { ...params, ...args }), /参数/);
  await f.list(); f.csrf("");
  await assert.rejects(f.service.request("set", { ...params, problemSlug: "two-sum", favorited: false }), /验证信息/);
  assert.ok(!f.requests.some(r => r.query.startsWith("mutation"))); f.service.dispose();
});

test("分页变化、重复、空分页不能伪装成完整快照", async () => {
  for (const invalid of [
    { questions: [], hasMore: true, totalLength: 2 },
    { questions: [{ titleSlug: "two-sum" }, { titleSlug: "two-sum" }], hasMore: false, totalLength: 2 },
    { questions: [{ titleSlug: "two-sum" }], hasMore: false, totalLength: 2 },
  ]) {
    const f = fixture();
    f.respond(({ query }) => query.includes("workbenchFavoriteQuestions") ? Response.json({ data: { favoriteQuestionList: invalid } }) : null);
    await assert.rejects(f.list(), /分页|完整/); f.service.dispose();
  }
});

test("403、429和 GraphQL 错误不能当成空收藏，限流后不继续请求", async () => {
  for (const response of [new Response("denied", { status: 403 }), new Response("rate", { status: 429 }), Response.json({ errors: [{ message: "bad query" }] })]) {
    const f = fixture(); f.respond(() => response);
    await assert.rejects(f.list(), /力扣/);
    if (response.status === 429) { await assert.rejects(f.list(), /频繁/); assert.equal(f.requests.length, 1); }
    f.service.dispose();
  }
});

test("写入响应丢失不自动重试，必须刷新核对后才允许下一次写入", async () => {
  const f = fixture(); await f.list();
  f.respond(({ query }) => { if (query.startsWith("mutation")) { f.rows.get("alice").add("group-anagrams"); throw new Error("socket closed"); } });
  const args = { ...params, problemSlug: "group-anagrams", favorited: true };
  await assert.rejects(f.service.request("set", args), /结果尚未确认/);
  await assert.rejects(f.service.request("set", args), /先刷新/);
  assert.equal(f.requests.filter(r => r.query.startsWith("mutation")).length, 1);
  f.respond(null); assert.ok((await f.list()).slugs.includes("group-anagrams"));
  await f.service.request("set", { ...args, favorited: false }); f.service.dispose();
});

test("重复读取合并请求，写入期间重复点击被拒绝", async () => {
  const f = fixture(); let release;
  f.respond(async ({ query }) => { if (query.includes("workbenchFavoriteLists")) await new Promise(resolve => { release = resolve; }); });
  const a = f.list(), b = f.list(); await new Promise(resolve => setImmediate(resolve)); release();
  assert.deepEqual(await a, await b); assert.equal(f.requests.length, 2);
  f.respond(async ({ query }) => { if (query.startsWith("mutation")) await new Promise(resolve => { release = resolve; }); });
  const args = { ...params, problemSlug: "two-sum", favorited: false };
  const write = f.service.request("set", args); await new Promise(resolve => setImmediate(resolve));
  await assert.rejects(f.service.request("set", args), /重复操作/); release(); await write;
  f.service.dispose();
});
