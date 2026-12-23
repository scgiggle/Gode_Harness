// 唯一官方题名使用本地映射；重名题只查询候选的官方状态，不猜测提交归属或读取提交详情。
const validSlug = slug => typeof slug === "string" && /^[a-zA-Z0-9-]{1,180}$/.test(slug);
const failure = message => Object.assign(new Error(message + "；原进度已保留，可使用完整同步"), { fullSyncRequired: true });

function createRecentProblemProgressResolver({ resolveTitles, request, beforeRequest, signal }) {
  const statuses = new Map();
  return async function resolve(rows) {
    signal?.throwIfAborted();
    if (!Array.isArray(rows) || rows.length > 100 || rows.some(row => typeof row.title !== "string" || typeof row.accepted !== "boolean"))
      throw failure("最近提交题目信息格式异常");
    const candidates = await resolveTitles(rows.map(row => row.title), signal);
    signal?.throwIfAborted();
    const ambiguous = [], missing = new Set(), result = new Map();
    for (const row of rows) {
      const slugs = candidates.get(row.title);
      if (!Array.isArray(slugs) || !slugs.length || slugs.some(slug => !validSlug(slug)))
        throw failure("本地题库未收录部分提交题目，请先同步题库");
      if (slugs.length === 1) {
        const slug = slugs[0];
        if (row.accepted || result.get(slug) !== "ac") result.set(slug, row.accepted ? "ac" : "notac");
      } else {
        ambiguous.push(slugs);
        for (const slug of slugs) if (!statuses.has(slug)) missing.add(slug);
      }
    }
    const slugs = [...missing];
    for (let start = 0; start < slugs.length; start += 20) {
      signal?.throwIfAborted();
      await beforeRequest();
      signal?.throwIfAborted();
      const batch = slugs.slice(start, start + 20);
      const variables = Object.fromEntries(batch.map((slug, i) => ["slug" + i, slug]));
      const declarations = batch.map((_, i) => `$slug${i}: String!`).join(",");
      const fields = batch.map((_, i) => `q${i}: question(titleSlug:$slug${i}) { titleSlug status }`).join("\n");
      const body = await request({ query: `query workbenchRecentProblemStatuses(${declarations}) { ${fields} }`, variables });
      signal?.throwIfAborted();
      if (body?.errors?.length || !body?.data || typeof body.data !== "object")
        throw new Error("力扣题目状态查询失败" + (body?.errors?.[0]?.message ? "：" + String(body.errors[0].message).slice(0, 160) : "，请稍后重试"));
      for (let i = 0; i < batch.length; i++) {
        const item = body.data["q" + i];
        if (!item || item.titleSlug !== batch[i] || !Object.hasOwn(item, "status")) throw failure("力扣题目状态身份不匹配");
        const status = String(item.status ?? "NOT_STARTED").toUpperCase();
        if (["AC", "ACCEPTED"].includes(status)) statuses.set(batch[i], "ac");
        else if (["TRIED", "NOTAC", "NOT_AC"].includes(status)) statuses.set(batch[i], "notac");
        else if (["NOT_STARTED", ""].includes(status)) statuses.set(batch[i], null);
        else throw failure("力扣题目状态格式已变化");
      }
    }
    for (const group of ambiguous) {
      if (!group.some(slug => statuses.get(slug))) throw failure("未能确认同名题目的做题状态");
      for (const slug of group) {
        const status = statuses.get(slug);
        if (status && (status === "ac" || result.get(slug) !== "ac")) result.set(slug, status);
      }
    }
    return result;
  };
}

module.exports = { createRecentProblemProgressResolver };
