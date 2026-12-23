// 从本机题库解析官方原名/译名。保留全部同名候选，交给提交编号核对，不做模糊猜测。
function createCatalogProblemResolver(resolveConnection) {
  let cached;
  return async function resolveTitles(titles, signal) {
    signal?.throwIfAborted();
    const connection = await resolveConnection();
    async function get(route) {
      const response = await fetch(`http://127.0.0.1:${connection.catalogPort}/api/catalog/${route}`, {
        signal: AbortSignal.any([AbortSignal.timeout(10000), ...(signal ? [signal] : [])]), redirect: "error",
      });
      if (!response.ok) throw new Error("本地题库不可用");
      return response.json();
    }
    const status = await get("status");
    if (status.service !== "gode-catalog" || !Number.isSafeInteger(status.saved) || status.saved < 1 || status.saved > 30000)
      throw new Error("请先同步本地题库");
    if (!cached || cached.version !== status.updatedAt || cached.port !== connection.catalogPort || cached.total !== status.saved) {
      const index = new Map();
      let offset = 0, total = status.saved;
      while (offset < total) {
        const page = await get(`problems?skip=${offset}&limit=500`);
        if (page.total !== total || page.updatedAt !== status.updatedAt || !Array.isArray(page.problems)
            || !page.problems.length || page.problems.length > 500 || offset + page.problems.length > total)
          throw new Error("本地题库正在更新，请稍后重试");
        for (const problem of page.problems) {
          if (typeof problem.slug !== "string" || !/^[a-zA-Z0-9-]{1,180}$/.test(problem.slug)) throw new Error("本地题目标识异常");
          for (const name of [problem.title, problem.english]) {
            if (typeof name !== "string" || !name.trim()) continue;
            const key = name.trim();
            if (!index.has(key)) index.set(key, new Set());
            index.get(key).add(problem.slug);
          }
        }
        offset += page.problems.length;
      }
      cached = { version: status.updatedAt, total, port: connection.catalogPort, index };
    }
    signal?.throwIfAborted();
    const result = new Map();
    for (const title of titles) {
      const slugs = typeof title === "string" ? cached.index.get(title.trim()) : null;
      if (slugs) result.set(title, [...slugs]);
    }
    return result;
  };
}
module.exports = { createCatalogProblemResolver };
