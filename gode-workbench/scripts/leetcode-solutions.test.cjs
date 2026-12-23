const { test } = require("node:test");
const assert = require("node:assert/strict");
const { createLeetcodeSolutions } = require("../electron/leetcode-solutions.cjs");

function fixture() {
  let identity = "alice:1";
  let respond = (_url, options) => JSON.parse(options.body).query.includes("workbenchSolutionList")
    ? { data: { questionSolutionArticles: { totalNum: 2, edges: [{ node: { slug: "hash-map", title: "哈希表解法", summary: "一次遍历", createdAt: "2026-11-09", hitCount: 42, tags: [{ slug: "array", name: "Array", nameTranslated: "数组" }, { slug: "java", name: "Java" }], author: { username: "alice", profile: { realName: "Alice", userSlug: "alice", userAvatar: "https://assets.leetcode.cn/alice.png" } } } }] } } }
    : { data: { solutionArticle: { slug: "hash-map", title: "哈希表解法", content: "## 思路\n```java\nreturn 1;\n```" } } };
  const requests = [];
  const service = createLeetcodeSolutions({
    scope: () => identity,
    accountSession: {
      cookies: { get: async () => [{ value: "private-csrf" }] },
      fetch: async (url, options) => {
        requests.push({ url, options });
        const result = await respond(url, options);
        return result instanceof Response ? result : Response.json(result);
      },
    },
  });
  return { service, requests, respond: value => { respond = value; }, identity: value => { identity = value; } };
}
const params = { problemSlug: "two-sum", slug: "hash-map" };

test("当前题目分页使用固定查询，返回数据不包含 Cookie", async () => {
  const f = fixture();
  const page = await f.service.request("list", { problemSlug: "two-sum" });
  assert.equal(page.rows[0].author.name, "Alice");
  assert.equal(page.rows[0].author.avatar, "https://assets.leetcode.cn/alice.png");
  assert.deepEqual(page.rows[0].tags, [{ slug: "array", name: "数组" }, { slug: "java", name: "Java" }]);
  assert.equal(page.hasMore, true);
  assert.equal(page.nextOffset, 1);
  assert.ok(!JSON.stringify(page).includes("private-csrf"));
  const request = f.requests[0];
  assert.equal(request.url, "https://leetcode.cn/graphql/");
  assert.equal(request.options.headers["x-csrftoken"], "private-csrf");
  assert.deepEqual(JSON.parse(request.options.body).variables, { questionSlug: "two-sum", skip: 0, first: 20 });
  await f.service.request("list", { problemSlug: "two-sum", offset: 20 });
  assert.equal(JSON.parse(f.requests[1].options.body).variables.skip, 20);
  f.service.dispose();
});

test("详情只能从对应题目的已读取列表选择，合并并发与缓存请求", async () => {
  const f = fixture();
  await assert.rejects(f.service.request("detail", params), /重新选择/);
  await f.service.request("list", { problemSlug: "two-sum" });
  await assert.rejects(f.service.request("detail", { ...params, problemSlug: "three-sum" }), /重新选择/);
  const [a, b] = await Promise.all([f.service.request("detail", params), f.service.request("detail", params)]);
  assert.equal(a, b);
  assert.ok(a.content.includes("return 1;"));
  await f.service.request("detail", params);
  assert.equal(f.requests.length, 2);
  f.identity("bob:2");
  await assert.rejects(f.service.request("detail", params), /重新选择/);
  f.service.dispose();
});

test("分页参数、URL 路径和未知动作不会进入网络", async () => {
  const f = fixture();
  for (const problemSlug of ["../admin", "a?b", "https://other.com", ""]) {
    await assert.rejects(f.service.request("list", { problemSlug }), /参数错误/);
  }
  await assert.rejects(f.service.request("list", { problemSlug: "two-sum", offset: -1 }), /参数错误/);
  assert.throws(() => f.service.request("submit", params), /不支持/);
  assert.equal(f.requests.length, 0);
  f.service.dispose();
});

test("退出账号时中止在途请求并丢弃迟到数据", async () => {
  const f = fixture();
  let release;
  f.respond(() => new Promise(resolve => { release = resolve; }));
  const pending = f.service.request("list", { problemSlug: "two-sum" });
  await new Promise(resolve => setImmediate(resolve));
  f.service.clear();
  assert.equal(f.requests[0].options.signal.aborted, true);
  release({ data: { questionSolutionArticles: { totalNum: 0, edges: [] } } });
  await assert.rejects(pending, /登录状态已变化/);
  f.service.dispose();
});

test("403、429 和验证页面返回可操作错误，限流不自动重复请求", async () => {
  for (const [response, pattern] of [[new Response("denied", { status: 403 }), /安全验证/], [new Response("slow", { status: 429 }), /过于频繁/], [new Response("<html>challenge</html>"), /验证页面/]]) {
    const f = fixture();
    f.respond(() => response);
    await assert.rejects(f.service.request("list", { problemSlug: "two-sum" }), pattern);
    if (response.status === 429) {
      await assert.rejects(f.service.request("list", { problemSlug: "two-sum" }), /过于频繁/);
      assert.equal(f.requests.length, 1);
    }
    f.service.dispose();
  }
});

test("权限不足、空正文、串位详情不当作成功内容缓存", async () => {
  for (const result of [{ errors: [{ message: "denied" }], data: { solutionArticle: null } }, { data: { solutionArticle: { slug: "hash-map", content: "" } } }, { data: { solutionArticle: { slug: "other", content: "incorrect" } } }]) {
    const f = fixture();
    await f.service.request("list", { problemSlug: "two-sum" });
    f.respond(() => result);
    await assert.rejects(f.service.request("detail", params), /权限|正文/);
    f.service.dispose();
  }
});

test("公开题解不要求登录，空列表正常结束", async () => {
  const f = fixture();
  f.identity("anonymous");
  f.respond(() => ({ data: { questionSolutionArticles: { totalNum: 0, edges: [] } } }));
  const page = await f.service.request("list", { problemSlug: "two-sum" });
  assert.equal(page.total, 0);
  assert.equal(page.hasMore, false);
  f.service.dispose();
  assert.throws(() => f.service.request("list", { problemSlug: "two-sum" }), /已关闭/);
});

const videoUuid = "4547de8a-5963-4caf-9281-c22ee751ab12";
const videoParams = { ...params, uuid: videoUuid };
const approvedVideo = () => ({ data: { videosVideoInfo: {
  canSee: true, status: "APPROVED", playAuth: "short-lived-playback-token",
  videoInfo: { videoId: "officialVideo1", coverUrl: "https://video.leetcode.cn/cover.jpg" },
  videoSize: { width: 1920, height: 1080 },
} } });
async function loadVideoArticle(f) {
  await f.service.request("list", { problemSlug: "two-sum" });
  f.respond(() => ({ data: { solutionArticle: { slug: params.slug, content: `![视频.mp4](${videoUuid})` } } }));
  await f.service.request("detail", params);
}

test("打开题解不获取视频授权，视频必须属于已读取的当前题解", async () => {
  const f = fixture();
  await assert.rejects(f.service.request("video", videoParams), /先打开/);
  assert.equal(f.requests.length, 0);
  await loadVideoArticle(f);
  assert.equal(f.requests.length, 2);
  await assert.rejects(f.service.request("video", { ...videoParams, slug: "other" }), /先打开/);
  await assert.rejects(f.service.request("video", { ...videoParams, uuid: "11111111-1111-1111-1111-111111111111" }), /先打开/);
  await assert.rejects(f.service.request("video", { ...videoParams, uuid: "../invalid" }), /参数错误/);
  assert.equal(f.requests.length, 2);
  f.service.dispose();
});

test("视频授权合并在途请求，重试重新取授权，不持久缓存短期凭据", async () => {
  const f = fixture(); await loadVideoArticle(f);
  f.respond(approvedVideo);
  const [a, b] = await Promise.all([f.service.request("video", videoParams), f.service.request("video", videoParams)]);
  assert.equal(a, b); assert.equal(a.width, 1920); assert.equal(a.videoId, "officialVideo1");
  assert.deepEqual(JSON.parse(f.requests[2].options.body).variables, { uuid: videoUuid });
  assert.match(JSON.parse(f.requests[2].options.body).query, /fetchType: PLAY_AUTH/);
  assert.ok(!JSON.stringify(a).includes("private-csrf"));
  await f.service.request("video", videoParams);
  assert.equal(f.requests.length, 4);
  f.service.dispose();
});

test("权限不足、未审核或授权缺失的视频不进入播放", async () => {
  for (const [changes, pattern] of [[{ canSee: false }, /权限/], [{ status: "PENDING" }, /尚未就绪/], [{ playAuth: "" }, /播放授权/], [{ videoInfo: { videoId: "https://other.com" } }, /播放授权/]]) {
    const f = fixture(); await loadVideoArticle(f);
    f.respond(() => { const result = approvedVideo(); Object.assign(result.data.videosVideoInfo, changes); return result; });
    await assert.rejects(f.service.request("video", videoParams), pattern);
    f.service.dispose();
  }
});

test("切换账号后丢弃迟到的视频授权，旧题解不能重用", async () => {
  const f = fixture(); await loadVideoArticle(f);
  let release; f.respond(() => new Promise(resolve => { release = resolve; }));
  const pendingVideo = f.service.request("video", videoParams);
  await new Promise(resolve => setImmediate(resolve));
  f.service.clear(); f.identity("bob:2");
  assert.equal(f.requests[2].options.signal.aborted, true);
  release(approvedVideo());
  await assert.rejects(pendingVideo, /登录状态已变化/);
  await assert.rejects(f.service.request("video", videoParams), /先打开/);
  f.service.dispose();
});

test("独立视频播放器脚本有效，远程 SDK 不进入工作台来源", () => {
  const { videoPlayerDocument } = require("../electron/leetcode-video-player.cjs");
  const { html, csp } = videoPlayerDocument();
  assert.doesNotThrow(() => new Function(html.match(/<script[^>]*>([\s\S]*?)<\/script>/)[1]));
  assert.match(csp, /frame-ancestors gode:\/\/workbench/);
  assert.match(csp, /script-src 'nonce-[^']+' 'unsafe-eval' https:\/\/g.alicdn.com/);
  const mainSource = require("node:fs").readFileSync(require("node:path").join(__dirname, "../electron/main.cjs"), "utf8");
  assert.ok(!mainSource.includes("unsafe-eval"));
  assert.ok(!html.includes("short-lived-playback-token"));
  assert.ok(html.includes('event.origin !== parentOrigin'));
  assert.ok(html.includes('autoplay:false'));
});
