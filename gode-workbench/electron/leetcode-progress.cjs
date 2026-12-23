// 日常进度同步只读取账号的最近提交；完整题库快照仍由 account 模块维护。
// 重叠五分钟覆盖秒级时间戳、请求期间的新提交及延迟判题；失败不推进检查点。
const OVERLAP_MS = 5 * 60000;
const MAX_PAGES = 10;
const FAILURE_CODES = new Set([11, 12, 13, 14, 15, 16, 20, 21]);
const FAILURE_NAMES = /^(Wrong Answer|Memory Limit Exceeded|Output Limit Exceeded|Time Limit Exceeded|Runtime Error|Compile Error|Compilation Error|Internal Error|Judging Failed|答案错误|解答错误|超出内存限制|超出输出限制|超出时间限制|运行错误|编译错误|判题失败)$/i;

function calibrationError(message) {
  const error = new Error(message + "；已保留原有进度，请使用完整同步校准");
  error.fullSyncRequired = true;
  return error;
}

async function collectRecentProgress({ since, requestPage, resolveProblemProgress, onPage = () => {}, signal }) {
  const boundary = Date.parse(since) - OVERLAP_MS;
  if (!Number.isFinite(boundary)) throw calibrationError("缺少有效的同步检查点");
  const progress = new Map();
  const seen = new Set();
  let offset = 0, lastKey = "", previousTime = Infinity;
  for (let page = 0; page < MAX_PAGES; page++) {
    signal?.throwIfAborted();
    const body = await requestPage({ offset, lastKey, limit: 100 });
    signal?.throwIfAborted();
    const rows = body?.submissions_dump;
    if (!Array.isArray(rows) || rows.length > 100 || typeof body.has_next !== "boolean"
        || (body.has_next && !rows.length))
      throw calibrationError("力扣最近提交记录格式异常");
    let reachedBoundary = false, added = 0;
    const recent = [];
    for (const row of rows) {
      const rawId = row?.id ?? row?.submission_id ?? row?.submissionId;
      const id = typeof rawId === "number" && Number.isSafeInteger(rawId) ? String(rawId) : rawId;
      const time = Number(row?.timestamp) * 1000;
      if (typeof id !== "string" || !/^[1-9]\d{0,19}$/.test(id)
          || !Number.isSafeInteger(time) || time <= 0 || time > Date.now() + 86400000)
        throw calibrationError("力扣最近提交记录缺少有效编号或时间");
      // 翻页时出现新提交可导致页面重叠；同一编号只处理一次。
      if (seen.has(id)) continue;
      if (time > previousTime) throw calibrationError("力扣最近提交记录顺序异常");
      previousTime = time;
      seen.add(id);
      added++;
      if (time < boundary) { reachedBoundary = true; continue; }
      // 全站列表不一定包含题目 slug；只为检查点以内的新记录核对题目，不下载代码。
      const slug = [row.title_slug, row.titleSlug, row.question?.titleSlug].find(value => value != null && value !== "");
      if (slug != null && (typeof slug !== "string" || !/^[a-zA-Z0-9-]{1,180}$/.test(slug)))
        throw calibrationError("力扣最近提交记录题目标识异常");
      const status = Number(row.status);
      const label = String(row.status_display ?? row.statusDisplay ?? "");
      const accepted = status === 10 || /^(Accepted|通过)$/i.test(label);
      if (!accepted && !FAILURE_CODES.has(status) && !FAILURE_NAMES.test(label)) {
        if (["Pending", "Judging", "判题中", "等待中"].some(s => label.toLowerCase().includes(s.toLowerCase()))
            || row.is_pending || status === 0)
          throw new Error("最近提交仍在判题，请稍后重试；原有进度和检查点已保留");
        throw calibrationError("力扣最近提交状态无法识别");
      }
      recent.push({ id, slug, accepted, time, title: typeof row.title === "string" ? row.title : "" });
    }
    const missing = recent.filter(row => row.slug == null);
    if (missing.length) {
      if (!resolveProblemProgress) throw calibrationError("力扣最近提交记录缺少题目标识");
      const resolved = await resolveProblemProgress(missing);
      signal?.throwIfAborted();
      if (!(resolved instanceof Map) || !resolved.size) throw calibrationError("无法确认最近提交对应的题目");
      for (const [slug, status] of resolved) {
        if (typeof slug !== "string" || !/^[a-zA-Z0-9-]{1,180}$/.test(slug) || !["ac", "notac"].includes(status))
          throw calibrationError("题目进度核对格式异常");
        if (status === "ac" || progress.get(slug) !== "ac") progress.set(slug, status);
      }
    }
    for (const row of recent) {
      const slug = row.slug;
      if (slug == null) continue;
      // 一道题有多次提交时，通过优先，不能被随后或之前的失败覆盖。
      if (row.accepted || progress.get(slug) !== "ac") progress.set(slug, row.accepted ? "ac" : "notac");
    }
    onPage(seen.size);
    if (reachedBoundary || !body.has_next) return progress;
    if (!added) throw calibrationError("力扣最近提交分页未前进");
    offset += rows.length;
    const cursor = body.last_key ?? "";
    if (!["string", "number"].includes(typeof cursor) || String(cursor).length > 2048)
      throw calibrationError("力扣最近提交分页标识异常");
    lastKey = String(cursor);
  }
  throw calibrationError("距离上次同步的提交较多，快速同步未覆盖全部记录");
}

module.exports = { collectRecentProgress };
