// 公开题解按需读取；Cookie 始终留在 Electron 力扣分区，不传入网页或 Java。
const { createSolutionComments } = require("./leetcode-solution-comments.cjs");
const LIST_QUERY = `query workbenchSolutionList($questionSlug: String!, $skip: Int!, $first: Int!) {
  questionSolutionArticles(questionSlug: $questionSlug, skip: $skip, first: $first) {
    totalNum edges { node {
      slug title summary createdAt hitCount
      author { username profile { userSlug realName userAvatar } }
      tags { name nameTranslated slug }
    } }
  }
}`;
const DETAIL_QUERY = `query workbenchSolutionArticle($slug: String!) {
  solutionArticle(slug: $slug) {
    slug title content createdAt topic { id commentCount }
    author { username profile { userSlug realName userAvatar } }
  }
}`;
const VIDEO_QUERY = `query workbenchSolutionVideo($uuid: UUID!) {
  videosVideoInfo(uuid: $uuid, fetchType: PLAY_AUTH) {
    playAuth status canSee articleChargeType
    videoInfo { videoId coverUrl } videoSize { width height }
  }
}`;
const validUuid = value => typeof value === "string" && /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(value);
const validSlug = value => typeof value === "string" && /^[a-zA-Z0-9_-]{1,240}$/.test(value);
const text = (value, limit = 300) => typeof value === "string" ? value.slice(0, limit) : "";
function authorOf(author) {
  return {
    name: text(author?.profile?.realName) || text(author?.username) || "力扣用户",
    slug: text(author?.profile?.userSlug),
    avatar: text(author?.profile?.userAvatar, 2000),
  };
}

function createLeetcodeSolutions({ accountSession, scope = () => "public" }) {
  let epoch = 0, disposed = false, cooldownUntil = 0;
  const controllers = new Set(), known = new Map(), details = new Map(), pending = new Map(), videos = new Map();
  const comments = createSolutionComments({ graphql, identity,
    readArticle: (owner, problemSlug, slug) => details.get(`${owner}:${problemSlug}:${slug}`) });
  function clear() {
    epoch++;
    for (const controller of controllers) controller.abort();
    controllers.clear(); known.clear(); details.clear(); pending.clear(); videos.clear();
    comments.clear();
  }
  function identity() {
    if (disposed) throw new Error("题解服务已关闭");
    return `${epoch}:${scope()}`;
  }
  function unchanged(owner) {
    if (owner !== identity()) throw new Error("力扣登录状态已变化，请重新打开题解");
  }
  async function graphql(query, variables, problemSlug, owner) {
    unchanged(owner);
    if (Date.now() < cooldownUntil) throw new Error("力扣请求过于频繁，请稍后重试");
    const controller = new AbortController();
    controllers.add(controller);
    try {
      const csrf = (await accountSession.cookies.get({ url: "https://leetcode.cn/", name: "csrftoken" }))[0]?.value;
      unchanged(owner);
      const response = await accountSession.fetch("https://leetcode.cn/graphql/", {
        method: "POST", credentials: "include", redirect: "error",
        headers: {
          "Content-Type": "application/json", Accept: "application/json",
          Origin: "https://leetcode.cn", Referer: `https://leetcode.cn/problems/${problemSlug}/solutions/`,
          ...(csrf ? { "x-csrftoken": csrf } : {}),
        },
        body: JSON.stringify({ query, variables }),
        signal: AbortSignal.any([controller.signal, AbortSignal.timeout(20000)]),
      });
      const operation = /query\s+workbenchSolution(\w+)/.exec(query)?.[1].toLowerCase() || "query";
      console.info(`[leetcode-solutions] ${operation} HTTP=${response.status}`);
      unchanged(owner);
      if (response.status === 429) {
        cooldownUntil = Date.now() + 60000;
        throw new Error("力扣请求过于频繁，请稍后重试");
      }
      if (response.status === 401 || response.status === 403)
        throw new Error("力扣要求登录或安全验证，请在力扣账号窗口完成后重试");
      if (!response.ok) throw new Error(`题解查询失败（HTTP ${response.status}），请稍后重试`);
      const raw = await response.text();
      unchanged(owner);
      if (raw.length > 3_000_000) throw new Error("题解内容过大，请在力扣查看原文");
      let body;
      try { body = JSON.parse(raw); }
      catch { throw new Error("力扣返回了验证页面，请在账号窗口完成验证后重试"); }
      if (body?.errors?.length || !body?.data)
        throw new Error("力扣暂未提供此题解，可能需要登录或对应权限，请在力扣查看原文");
      return body.data;
    } catch (error) {
      unchanged(owner);
      if (/力扣|题解/.test(error.message || "")) throw error;
      throw new Error("连接力扣题解失败或超时，请检查网络后重试");
    } finally { controllers.delete(controller); }
  }
  async function list({ problemSlug, offset = 0 } = {}) {
    if (!validSlug(problemSlug) || !Number.isSafeInteger(offset) || offset < 0 || offset > 1000000)
      throw new Error("题解分页参数错误");
    const owner = identity();
    const data = (await graphql(LIST_QUERY, { questionSlug: problemSlug, skip: offset, first: 20 }, problemSlug, owner)).questionSolutionArticles;
    if (!data || !Number.isSafeInteger(data.totalNum) || data.totalNum < 0 || !Array.isArray(data.edges) || data.edges.length > 20)
      throw new Error("力扣题解列表格式异常，请刷新重试");
    const rows = data.edges.map(edge => {
      const node = edge?.node;
      if (!node || !validSlug(node.slug) || typeof node.title !== "string")
        throw new Error("力扣题解列表格式异常，请刷新重试");
      const row = {
        problemSlug, slug: node.slug, title: text(node.title), summary: text(node.summary, 1000),
        author: authorOf(node.author), createdAt: text(node.createdAt, 80),
        views: Number.isSafeInteger(node.hitCount) && node.hitCount >= 0 ? node.hitCount : null,
        tags: Array.isArray(node.tags) ? node.tags.slice(0, 12).map(tag => ({
          slug: text(tag?.slug, 100), name: text(tag?.nameTranslated || tag?.name, 100),
        })).filter(tag => tag.name) : [],
      };
      known.set(`${owner}:${problemSlug}:${row.slug}`, row);
      if (known.size > 2000) known.delete(known.keys().next().value);
      return row;
    });
    if (!rows.length && offset < data.totalNum) throw new Error("力扣未返回题解分页，请稍后重试");
    return { problemSlug, rows, total: data.totalNum, nextOffset: offset + rows.length, hasMore: offset + rows.length < data.totalNum };
  }
  async function detail({ problemSlug, slug } = {}) {
    if (!validSlug(problemSlug) || !validSlug(slug)) throw new Error("题解参数错误");
    const owner = identity(), key = `${owner}:${problemSlug}:${slug}`;
    const row = known.get(key);
    if (!row) throw new Error("请从当前题目的题解列表重新选择题解");
    if (details.has(key)) return details.get(key);
    if (pending.has(key)) return pending.get(key);
    const task = (async () => {
      const article = (await graphql(DETAIL_QUERY, { slug }, problemSlug, owner)).solutionArticle;
      if (!article || article.slug !== slug || typeof article.content !== "string" || !article.content.trim())
        throw new Error("此题解正文暂不可用，可能需要账号权限，请在力扣查看原文");
      const result = { ...row, title: text(article.title) || row.title,
        author: article.author ? authorOf(article.author) : row.author,
        content: article.content,
        topicId: Number.isInteger(article.topic?.id) && article.topic.id > 0 ? article.topic.id : null,
        commentCount: Number.isSafeInteger(article.topic?.commentCount) && article.topic.commentCount >= 0 ? article.topic.commentCount : null };
      details.set(key, result);
      if (details.size > 30) details.delete(details.keys().next().value);
      return result;
    })();
    pending.set(key, task);
    try { return await task; }
    finally { if (pending.get(key) === task) pending.delete(key); }
  }
  async function video({ problemSlug, slug, uuid } = {}) {
    if (!validSlug(problemSlug) || !validSlug(slug) || !validUuid(uuid)) throw new Error("题解视频参数错误");
    const owner = identity(), articleKey = `${owner}:${problemSlug}:${slug}`;
    const article = details.get(articleKey);
    // 视频授权只能来自已经打开的题解，不能借 IPC 查询任意视频。
    const references = article && Array.from(article.content.matchAll(/!\[[^\]\r\n]*\]\(\s*<?([0-9a-f-]{36})>?(?:\s+"[^"]*")?\s*\)/gi), match => match[1].toLowerCase());
    if (!references?.includes(uuid.toLowerCase())) throw new Error("请先打开包含此视频的题解，再加载视频");
    const key = `${articleKey}:${uuid.toLowerCase()}`;
    if (videos.has(key)) return videos.get(key);
    const task = (async () => {
      const data = (await graphql(VIDEO_QUERY, { uuid }, problemSlug, owner)).videosVideoInfo;
      if (!data || data.canSee !== true) throw new Error("此视频需要力扣登录或对应权限，请在账号窗口确认后重试");
      if (data.status !== "APPROVED") throw new Error("此视频尚未就绪，可能正在审核或转码，请稍后重试");
      if (!data.videoInfo || !/^[a-zA-Z0-9_-]{1,128}$/.test(data.videoInfo.videoId || "") ||
        typeof data.playAuth !== "string" || !data.playAuth || data.playAuth.length > 50000)
        throw new Error("力扣暂未返回视频播放授权，请稍后重试");
      return {
        problemSlug, slug, uuid, videoId: data.videoInfo.videoId, playAuth: data.playAuth,
        coverUrl: text(data.videoInfo.coverUrl, 4000),
        width: Number.isInteger(data.videoSize?.width) && data.videoSize.width > 0 && data.videoSize.width <= 16384 ? data.videoSize.width : 1920,
        height: Number.isInteger(data.videoSize?.height) && data.videoSize.height > 0 && data.videoSize.height <= 16384 ? data.videoSize.height : 1080,
      };
    })();
    videos.set(key, task);
    try { return await task; }
    finally { if (videos.get(key) === task) videos.delete(key); }
  }
  return {
    request(action, params) {
      identity();
      if (action === "list") return list(params);
      if (action === "detail") return detail(params);
      if (action === "video") return video(params);
      if (action === "comments" || action === "comment-replies") return comments.request(action, params);
      throw new Error("不支持的题解操作，请完全退出并重启桌面应用");
    },
    clear, isActive: () => controllers.size > 0,
    dispose() { clear(); disposed = true; },
  };
}
module.exports = { createLeetcodeSolutions };
