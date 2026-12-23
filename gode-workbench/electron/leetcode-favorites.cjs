// 只同步力扣默认收藏夹；Cookie 和写入请求均留在主进程。
const LISTS = `query workbenchFavoriteLists {
  myCreatedFavoriteList { favorites { slug name isDefaultList } hasMore totalLength }
}`;
const QUESTIONS = `query workbenchFavoriteQuestions($slug:String!,$skip:Int!) {
  favoriteQuestionList(favoriteSlug:$slug,skip:$skip,limit:100,version:"v2") {
    questions { titleSlug } hasMore totalLength
  }
}`;
const ADD = `mutation workbenchFavoriteAdd($questionSlug:String!) {
  addQuestionToDefaultFavoriteV2(questionSlug:$questionSlug) { ok error }
}`;
const REMOVE = `mutation workbenchFavoriteRemove($favoriteSlug:String!,$questionSlug:String!) {
  removeQuestionFromFavoriteV2(favoriteSlug:$favoriteSlug,questionSlug:$questionSlug) { ok error }
}`;
const slugOk = value => typeof value === "string" && /^[a-zA-Z0-9_-]{1,240}$/.test(value);
const scope = owner => JSON.stringify([owner.slug, owner.generation]);

function createLeetcodeFavorites({ accountSession, currentAccount, verifyAccount, confirmAccount = async () => {}, httpTimeoutMs = 20000 }) {
  const controllers = new Set(), snapshots = new Map(), reads = new Map(), writes = new Map(), uncertain = new Set();
  let disposed = false, cooldownUntil = 0;
  function same(owner) {
    const now = currentAccount();
    if (disposed || !now || now.slug !== owner.slug || now.generation !== owner.generation)
      throw new Error("力扣账号已变化，请重新打开收藏");
  }
  function clear() {
    for (const controller of controllers) controller.abort();
    controllers.clear(); snapshots.clear(); reads.clear(); writes.clear(); uncertain.clear();
  }
  async function graphql(query, variables, owner, mutation = false) {
    same(owner);
    if (Date.now() < cooldownUntil) throw new Error("力扣请求过于频繁，请稍后刷新收藏");
    const controller = new AbortController(); controllers.add(controller);
    let sent = false;
    try {
      const csrf = (await accountSession.cookies.get({ url: "https://leetcode.cn/", name: "csrftoken" }))[0]?.value;
      same(owner);
      if (mutation && !csrf) throw new Error("力扣登录验证信息不完整，请重新登录后操作收藏");
      sent = true;
      const response = await accountSession.fetch("https://leetcode.cn/graphql/", {
        method: "POST", credentials: "include", redirect: "error",
        headers: { "Content-Type": "application/json", Accept: "application/json", Origin: "https://leetcode.cn",
          Referer: "https://leetcode.cn/problem-list/", ...(csrf ? { "x-csrftoken": csrf } : {}) },
        body: JSON.stringify({ query, variables }),
        signal: AbortSignal.any([controller.signal, AbortSignal.timeout(httpTimeoutMs)]),
      });
      console.info(`[leetcode-favorites] ${mutation ? "write" : "read"} HTTP=${response.status}`);
      same(owner);
      if (response.status === 429) { cooldownUntil = Date.now() + 60000; throw new Error("力扣请求过于频繁，请稍后刷新收藏"); }
      if (response.status === 401 || response.status === 403)
        throw new Error("力扣要求登录或安全验证，请在账号窗口完成后重试");
      if (!response.ok) throw new Error(`力扣收藏接口 HTTP ${response.status}`);
      const text = await response.text();
      same(owner);
      if (text.length > 2_000_000) throw new Error("力扣收藏返回内容过大");
      let body;
      try { body = JSON.parse(text); } catch { throw new Error("力扣收藏返回非 JSON 内容，请完成登录验证后重试"); }
      if (!body?.data || body.errors?.length) throw new Error("力扣收藏查询或写入失败，请刷新后重试");
      await confirmAccount(owner); same(owner);
      return body.data;
    } catch (cause) {
      const message = /力扣|账号/.test(cause.message || "") ? cause.message : "连接力扣收藏失败或超时";
      const error = new Error(message + (mutation && sent ? "；收藏结果尚未确认，请刷新收藏后再操作" : ""));
      error.uncertainWrite = mutation && sent;
      throw error;
    } finally { controllers.delete(controller); }
  }
  const publicSnapshot = (owner, snapshot) => ({
    accountSlug: owner.slug, slugs: [...snapshot.slugs], updatedAt: snapshot.updatedAt,
  });
  async function readSnapshot(owner) {
    const key = scope(owner);
    if (reads.has(key)) return reads.get(key);
    const task = (async () => {
      const lists = (await graphql(LISTS, {}, owner)).myCreatedFavoriteList;
      if (!lists || !Array.isArray(lists.favorites) || lists.favorites.length > 10000 || typeof lists.hasMore !== "boolean")
        throw new Error("力扣收藏夹列表格式异常，请刷新后重试");
      const defaults = lists.favorites.filter(item => item?.isDefaultList === true);
      if (defaults.length > 1 || (!defaults.length && lists.hasMore))
        throw new Error("未能定位力扣默认收藏夹，请在官网确认后刷新");
      const favorite = defaults[0];
      if (favorite && !slugOk(favorite.slug)) throw new Error("力扣默认收藏夹标识异常");
      const slugs = new Set();
      let skip = 0, total;
      if (favorite) for (;;) {
        const page = (await graphql(QUESTIONS, { slug: favorite.slug, skip }, owner)).favoriteQuestionList;
        if (!page || !Array.isArray(page.questions) || page.questions.length > 100 || typeof page.hasMore !== "boolean"
          || !Number.isSafeInteger(page.totalLength) || page.totalLength < 0 || page.totalLength > 100000
          || (total !== undefined && total !== page.totalLength))
          throw new Error("力扣收藏列表发生变化或格式异常，请重新同步");
        total = page.totalLength;
        for (const row of page.questions) {
          if (!slugOk(row?.titleSlug) || slugs.has(row.titleSlug)) throw new Error("力扣收藏分页重复或格式异常，请重新同步");
          slugs.add(row.titleSlug);
        }
        skip += page.questions.length;
        if (!page.hasMore) break;
        if (!page.questions.length || skip >= total) throw new Error("力扣收藏分页不完整，请重新同步");
      }
      if (favorite && slugs.size !== total) throw new Error("力扣收藏同步不完整，请重新同步");
      same(owner);
      const snapshot = { favoriteSlug: favorite?.slug || "", slugs, updatedAt: new Date().toISOString() };
      snapshots.set(key, snapshot); uncertain.delete(key);
      return snapshot;
    })();
    reads.set(key, task);
    try { return await task; } finally { if (reads.get(key) === task) reads.delete(key); }
  }
  async function request(action, params) {
    if (disposed) throw new Error("力扣收藏服务已关闭");
    if (!["list", "set"].includes(action) || !slugOk(params?.accountSlug)
      || (action === "set" && (!slugOk(params.problemSlug) || typeof params.favorited !== "boolean")))
      throw new Error("力扣收藏参数错误");
    const owner = action === "set" ? await verifyAccount() : currentAccount() || await verifyAccount();
    same(owner);
    if (params.accountSlug !== owner.slug) throw new Error("力扣账号已变化，请重新打开收藏");
    const key = scope(owner);
    if (action === "list") {
      if (writes.has(key)) { try { await writes.get(key); } catch { /* 只重新读取，不重试写入。 */ } }
      same(owner);
      return publicSnapshot(owner, await readSnapshot(owner));
    }
    if (writes.has(key)) throw new Error("收藏正在同步，请勿重复操作");
    if (uncertain.has(key)) throw new Error("上次收藏结果尚未确认，请先刷新收藏再操作");
    const task = (async () => {
      if (reads.has(key)) await reads.get(key);
      const snapshot = snapshots.get(key) || await readSnapshot(owner);
      same(owner);
      if (!params.favorited && !snapshot.favoriteSlug) return publicSnapshot(owner, snapshot);
      const operation = params.favorited ? "addQuestionToDefaultFavoriteV2" : "removeQuestionFromFavoriteV2";
      const variables = { questionSlug: params.problemSlug,
        ...(!params.favorited ? { favoriteSlug: snapshot.favoriteSlug } : {}) };
      let data;
      try { data = await graphql(params.favorited ? ADD : REMOVE, variables, owner, true); }
      catch (cause) { if (cause.uncertainWrite) uncertain.add(key); throw cause; }
      if (data[operation]?.ok !== true) throw new Error("力扣未确认收藏操作，请刷新收藏后重试");
      same(owner);
      const slugs = new Set(snapshot.slugs);
      if (params.favorited) slugs.add(params.problemSlug); else slugs.delete(params.problemSlug);
      const next = { ...snapshot, slugs, updatedAt: new Date().toISOString() };
      // 空账号首次收藏后，下一次取消前需要获取新创建的默认收藏夹标识。
      if (params.favorited && !next.favoriteSlug) snapshots.delete(key); else snapshots.set(key, next);
      return publicSnapshot(owner, next);
    })();
    writes.set(key, task);
    try { return await task; } finally { if (writes.get(key) === task) writes.delete(key); }
  }
  return { request, clear, isActive: () => controllers.size > 0 || writes.size > 0,
    dispose() { disposed = true; clear(); } };
}
module.exports = { createLeetcodeFavorites };
