const { test } = require("node:test");
const assert = require("node:assert/strict");
const { createLeetcodeSolutions } = require("../electron/leetcode-solutions.cjs");
const article = { problemSlug: "two-sum", slug: "hash-map" };
const node = (id = "101", changes = {}) => ({ id, numChildren: 8, pinned: true, isEdited: false,
  post: { content: "**一次遍历**\n```java\nreturn 1;\n```", creationDate: 1611805091, voteUpCount: 123,
    status: "Open", anonymous: false, author: { username: "alice", profile: { realName: "Alice", userSlug: "alice", userAvatar: "https://assets.leetcode.cn/alice.png" } } }, ...changes });
function fixture() {
  const requests = []; let identity = "alice", respond;
  const service = createLeetcodeSolutions({ scope: () => identity, accountSession: {
    cookies: { get: async () => [{ value: "private-csrf" }] },
    fetch: async (url, options) => {
      const { query, variables } = JSON.parse(options.body); requests.push({ query, variables, url, signal: options.signal });
      if (query.includes("workbenchSolutionList")) return Response.json({ data: { questionSolutionArticles: { totalNum: 2,
        edges: ["hash-map", "other"].map(slug => ({ node: { slug, title: slug } })) } } });
      if (query.includes("workbenchSolutionArticle")) return Response.json({ data: { solutionArticle: {
        slug: variables.slug, content: "正文", topic: { id: variables.slug === "other" ? 200 : 434597, commentCount: 10 },
      } } });
      if (respond) return await respond(query, variables, options);
      return Response.json({ data: query.includes("workbenchSolutionCommentReplies")
        ? { commentReplyConnection: { totalNum: 1, edges: [{ node: node("201", { numChildren: 0 }) }] } }
        : { commonTopicComments: { totalNum: 2, edges: [{ node: node() }] } } });
    },
  } });
  return { service, requests, respond: fn => { respond = fn; }, identity: value => { identity = value; },
    open: async (slug = article.slug) => { await service.request("list", { problemSlug: article.problemSlug }); return service.request("detail", { ...article, slug }); } };
}

test("评论只从已打开题解读取，分页和排序参数不会组成任意网络请求", async () => {
  const f = fixture();
  await assert.rejects(f.service.request("comments", article), /先从/);
  for (const changes of [{ slug: "../bad" }, { offset: -1 }, { offset: 0.2 }, { offset: 1000001 }, { order: "any" }])
    await assert.rejects(f.service.request("comments", { ...article, ...changes }), /参数错误/);
  await assert.rejects(f.service.request("comment-replies", { ...article, commentId: "https://other.com" }), /参数错误/);
  assert.equal(f.requests.length, 0);
  const detail = await f.open(); assert.equal(detail.topicId, 434597);
  // 用户提供的任意讨论 ID 被忽略，使用实际题解的 topic.id。
  const page = await f.service.request("comments", { ...article, topicId: 999 });
  assert.deepEqual(f.requests[2].variables, { topicId: 434597, orderBy: "HOT", skip: 0 });
  assert.match(f.requests[2].query, /first: 10/);
  assert.equal(page.rows[0].author.name, "Alice"); assert.equal(page.rows[0].likes, 123);
  assert.equal(page.nextOffset, 1); assert.equal(page.hasMore, true);
  assert.ok(!JSON.stringify(page).includes("private-csrf"));
  await f.service.request("comments", { ...article, order: "newest", offset: 10 });
  assert.deepEqual(f.requests[3].variables, { topicId: 434597, orderBy: "NEW_TO_OLD", skip: 10 });
  f.service.dispose();
});

test("回复必须来自当前题解已加载的主评论，不能跨题解或跨账号查询", async () => {
  const f = fixture(); await f.open();
  await assert.rejects(f.service.request("comment-replies", { ...article, commentId: "101" }), /先加载/);
  await f.service.request("comments", article);
  const replies = await f.service.request("comment-replies", { ...article, commentId: "101" });
  assert.deepEqual(f.requests.at(-1).variables, { commentId: "101", skip: 0 });
  assert.match(f.requests.at(-1).query, /first: 5/);
  assert.equal(replies.commentId, "101"); assert.equal(replies.rows[0].id, "201"); assert.equal(replies.hasMore, false);
  await f.open("other");
  await assert.rejects(f.service.request("comment-replies", { ...article, slug: "other", commentId: "101" }), /先加载/);
  f.identity("bob");
  await assert.rejects(f.service.request("comment-replies", { ...article, commentId: "101" }), /先从/);
  f.service.dispose();
});

test("匿名和不可见评论不暴露作者或隐藏正文", async () => {
  const f = fixture(); await f.open();
  const secret = { username: "private-name", profile: { realName: "private-name", userSlug: "private-name" } };
  f.respond(() => Response.json({ data: { commonTopicComments: { totalNum: 2, edges: [
    { node: node("101", { post: { ...node().post, anonymous: true, author: secret, realAuthor: secret } }) },
    { node: node("102", { post: { ...node().post, status: "Muted", content: "hidden-secret", author: secret } }) },
  ] } } }));
  const page = await f.service.request("comments", article);
  assert.equal(page.rows[0].author.name, "匿名用户");
  assert.equal(page.rows[1].hidden, true); assert.equal(page.rows[1].content, "这条评论暂不可见");
  assert.ok(!JSON.stringify(page).includes("private-name")); assert.ok(!JSON.stringify(page).includes("hidden-secret"));
  assert.ok(!f.requests.at(-1).query.includes("realAuthor"));
  f.service.dispose();
});

test("同页合并在途请求，刷新重新读取；清理账号时中止并丢弃迟到评论", async () => {
  const f = fixture(); await f.open();
  const [a, b] = await Promise.all([f.service.request("comments", article), f.service.request("comments", article)]);
  assert.equal(a, b); assert.equal(f.requests.length, 3);
  await f.service.request("comments", article); assert.equal(f.requests.length, 4);
  let release;
  f.respond(() => new Promise(resolve => { release = resolve; }));
  const pending = f.service.request("comments", { ...article, offset: 1 });
  await new Promise(resolve => setImmediate(resolve));
  f.service.clear(); assert.equal(f.requests.at(-1).signal.aborted, true);
  release(Response.json({ data: { commonTopicComments: { totalNum: 2, edges: [{ node: node("102") }] } } }));
  await assert.rejects(pending, /登录状态已变化/);
  await assert.rejects(f.service.request("comment-replies", { ...article, commentId: "101" }), /先从/);
  f.service.dispose();
});

test("异常数据、验证码及限流不伪装为空评论", async () => {
  for (const [response, pattern] of [
    [Response.json({ data: { commonTopicComments: { totalNum: 2, edges: [] } } }), /未返回/],
    [Response.json({ data: { commonTopicComments: { totalNum: 1, edges: [{ node: node("../bad") }] } } }), /格式异常/],
    [Response.json({ data: { commonTopicComments: null } }), /格式异常/],
    [new Response("denied", { status: 403 }), /安全验证/],
    [new Response("slow", { status: 429 }), /过于频繁/],
  ]) {
    const f = fixture(); await f.open(); f.respond(() => response);
    await assert.rejects(f.service.request("comments", article), pattern);
    if (response.status === 429) { await assert.rejects(f.service.request("comments", article), /过于频繁/); assert.equal(f.requests.length, 3); }
    f.service.dispose();
  }
});

test("失败可以重试，空列表正常结束；没有讨论 ID 不发起评论查询", async () => {
  const f = fixture(); await f.open(); f.respond(() => new Response("failed", { status: 503 }));
  await assert.rejects(f.service.request("comments", article), /503/);
  f.respond(() => Response.json({ data: { commonTopicComments: { totalNum: 0, edges: [] } } }));
  const page = await f.service.request("comments", article);
  assert.equal(page.hasMore, false); assert.deepEqual(page.rows, []);
  f.service.dispose();
  const { createSolutionComments } = require("../electron/leetcode-solution-comments.cjs");
  const noTopic = createSolutionComments({ identity: () => "anonymous", readArticle: () => ({ topicId: null }), graphql: () => assert.fail("should not fetch") });
  await assert.rejects(noTopic.request("comments", article), /暂未提供/);
});
