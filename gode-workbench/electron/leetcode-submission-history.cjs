// 复用账号分区的请求器；不接收任意 URL，详情只能来自当前账号查询过的列表。
const { normalizeStatistics } = require("./leetcode-submission-statistics.cjs");
const DETAIL_QUERY = `query workbenchSubmissionDetail($submissionId: ID!) {
  submissionDetail(submissionId: $submissionId) {
    id code runtimePercentile memoryPercentile
    passedTestCaseCnt totalTestCaseCnt stdOutput
    ... on GeneralSubmissionNode {
      outputDetail { compileError runtimeError lastTestcase input codeOutput expectedOutput }
    }
    ... on ContestSubmissionNode {
      outputDetail { compileError runtimeError lastTestcase input codeOutput expectedOutput }
    }
  }
}`;
const text = (value, max = 300) =>
  typeof value === "string" ? value.slice(0, max) : "";
const validId = (id) => typeof id === "string" && /^[1-9]\d{0,19}$/.test(id);
const validSlug = (slug) => typeof slug === "string" && /^[a-zA-Z0-9-]{1,180}$/.test(slug);

function normalizeFailure(data) {
  // 与官网历史提交查询保持一致：错误和用例位于具体提交类型的 outputDetail 中。
  const output = data.outputDetail && typeof data.outputDetail === "object"
    && !Array.isArray(data.outputDetail) ? data.outputDetail : {};
  let truncated = false;
  const diagnostic = value => {
    if (Array.isArray(value)) {
      if (!value.every(item => typeof item === "string" || typeof item === "number" || typeof item === "boolean")) return null;
      value = value.join("\n");
    }
    if (typeof value !== "string" && typeof value !== "number" && typeof value !== "boolean") return null;
    const raw = String(value);
    if (raw.length > 50000) truncated = true;
    return raw.slice(0, 50000);
  };
  const count = value => Number.isSafeInteger(value) && value >= 0 ? value : null;
  return {
    compileError: diagnostic(output.compileError),
    runtimeError: diagnostic(output.runtimeError),
    input: diagnostic(output.lastTestcase ?? output.input),
    output: diagnostic(output.codeOutput),
    expected: diagnostic(output.expectedOutput),
    stdout: diagnostic(data.stdOutput),
    passedCases: count(data.passedTestCaseCnt),
    totalCases: count(data.totalTestCaseCnt),
    truncated,
  };
}

function normalizeRow(row, requestedSlug) {
  if (!row || typeof row !== "object") throw new Error("力扣提交记录格式异常，请刷新重试");
  const rawId = row.id ?? row.submission_id ?? row.submissionId;
  const id = typeof rawId === "number" && Number.isSafeInteger(rawId)
    ? String(rawId) : rawId;
  if (!validId(id))
    throw new Error("力扣提交记录缺少有效的提交编号，请刷新重试");
  // 单题接口不一定重复返回 title_slug；题目身份来自已校验的请求路径。
  // 返回值明确指向其他题目时仍拒绝，不能把串位记录标记成当前题目。
  const slug = row.title_slug || row.titleSlug || requestedSlug;
  if (!validSlug(slug) || slug !== requestedSlug)
    throw new Error("力扣返回了其他题目的记录，请刷新重试");
  const timestamp = Number(row.timestamp);
  return {
    id, slug,
    title: text(row.title) || slug,
    language: text(row.lang, 50),
    status: text(row.status_display ?? row.statusDisplay) || "未知状态",
    accepted: row.status === 10 || /^(Accepted|通过)$/i.test(row.status_display ?? row.statusDisplay ?? ""),
    runtime: text(row.runtime, 100),
    memory: text(row.memory, 100),
    timestamp: Number.isFinite(timestamp) && timestamp > 0 && timestamp < 8640000000000 ? timestamp : null,
  };
}

function createSubmissionHistory({ requestJson, currentAccount, verifyAccount, sameAccount }) {
  let owner = "";
  const known = new Map();
  const inFlight = new Map();
  const detailPercentiles = new Map();
  const statisticsCache = new Map();
  const statisticsInFlight = new Map();
  function clear() {
    owner = "";
    known.clear();
    inFlight.clear();
    detailPercentiles.clear();
    statisticsCache.clear();
    statisticsInFlight.clear();
  }
  async function identity(params) {
    const account = currentAccount() || await verifyAccount();
    sameAccount(account);
    if (typeof params?.accountSlug !== "string" || params.accountSlug !== account.slug)
      throw new Error("力扣账号已变化，请重新打开提交记录");
    const next = JSON.stringify([account.slug, account.generation]);
    if (owner !== next) {
      clear();
      owner = next;
    }
    return account;
  }
  async function list(params) {
    const account = await identity(params);
    const { slug, offset = 0, lastKey = "" } = params;
    if (!validSlug(slug) || !Number.isSafeInteger(offset) || offset < 0 || offset > 10000000
      || typeof lastKey !== "string" || lastKey.length > 2048)
      throw new Error("提交记录分页参数错误");
    const query = new URLSearchParams({ offset: String(offset), limit: "20", lastkey: lastKey });
    const route = `/api/submissions/${slug}/?${query}`;
    const body = await requestJson(route, account, {
      operation: "history-list",
      referer: `https://leetcode.cn/problems/${slug}/submissions/`,
    });
    sameAccount(account);
    if (!Array.isArray(body.submissions_dump) || body.submissions_dump.length > 100
      || typeof body.has_next !== "boolean")
      throw new Error("力扣未返回有效的提交列表，请在力扣登录窗口完成验证后重试");
    if (body.has_next && !body.submissions_dump.length)
      throw new Error("力扣分页未返回记录，请稍后重试");
    const rows = body.submissions_dump.map(row => normalizeRow(row, slug));
    for (const row of rows) known.set(row.id, row);
    return {
      accountSlug: account.slug, rows, hasMore: body.has_next,
      nextOffset: offset + body.submissions_dump.length,
      lastKey: text(body.last_key, 2048),
    };
  }
  async function detail(params) {
    const account = await identity(params);
    const id = params?.submissionId;
    const row = validId(id) && known.get(id);
    if (!row) throw new Error("请从当前账号的提交记录中选择一条记录");
    const requestKey = `${owner}:${id}`;
    if (inFlight.has(requestKey)) return inFlight.get(requestKey);
    const task = (async () => {
      const body = await requestJson("/graphql/", account, {
        operation: "history-detail",
        referer: `https://leetcode.cn/submissions/detail/${id}/`,
        body: { query: DETAIL_QUERY, variables: { submissionId: id } },
      });
      sameAccount(account);
      const data = body.data?.submissionDetail;
      // 非通过提交可能没有性能统计；代码本身有效时仍展示详情。
      if (!data || String(data.id) !== id || typeof data.code !== "string")
        throw new Error("力扣暂未提供该提交的代码详情，可稍后重试或在官网查看");
      const percentiles = {
        runtimePercentile: percentile(data.runtimePercentile),
        memoryPercentile: percentile(data.memoryPercentile),
      };
      const failure = row.accepted ? null : normalizeFailure(data);
      // GraphQL 可能只返回部分字段；仍保留有效代码，并允许重试错误详情。
      const failureNotice = !row.accepted && body.errors?.some(error =>
        Array.isArray(error.path) && ["outputDetail", "stdOutput", "passedTestCaseCnt", "totalTestCaseCnt"]
          .some(field => error.path.includes(field)))
        ? "力扣暂时无法读取完整错误详情，请重试或在官网查看。" : "";
      detailPercentiles.set(id, percentiles);
      return {
        ...row, accountSlug: account.slug,
        code: data.code.slice(0, 500000),
        codeTruncated: data.code.length > 500000,
        failure, failureNotice,
        ...percentiles,
      };
    })();
    inFlight.set(requestKey, task);
    try { return await task; }
    finally { if (inFlight.get(requestKey) === task) inFlight.delete(requestKey); }
  }
  async function statistics(params) {
    const account = await identity(params);
    const id = params?.submissionId;
    const row = validId(id) && known.get(id);
    if (!row?.accepted) throw new Error("请从当前账号的记录中选择已通过的提交查看分布");
    const requestKey = `${owner}:${id}`;
    const cached = statisticsCache.get(requestKey);
    if (cached && !cached.notice) return cached;
    if (statisticsInFlight.has(requestKey)) return statisticsInFlight.get(requestKey);
    const task = (async () => {
      const options = {
        referer: `https://leetcode.cn/submissions/detail/${id}/`,
        timeout: 12000,
      };
      // 代码详情独立加载；任一分布接口失败不影响代码或另一个图表。
      const responses = await Promise.allSettled([
        requestJson(`/submissions/api/runtime_distribution/${id}/`, account, {
          ...options, operation: "history-runtime",
        }),
        requestJson(`/submissions/api/memory_distribution/${id}/`, account, {
          ...options, operation: "history-memory",
        }),
      ]);
      sameAccount(account);
      const value = index => responses[index].status === "fulfilled" ? responses[index].value : null;
      const data = normalizeStatistics(null, value(0), value(1), detailPercentiles.get(id));
      const result = {
        ...data, accountSlug: account.slug, submissionId: id,
        notice: data.runtimeDistribution.length && data.memoryDistribution.length
          ? "" : "部分分布数据暂不可用，可稍后刷新。",
      };
      statisticsCache.set(requestKey, result);
      return result;
    })();
    statisticsInFlight.set(requestKey, task);
    try { return await task; }
    finally {
      if (statisticsInFlight.get(requestKey) === task) statisticsInFlight.delete(requestKey);
    }
  }
  return {
    list, detail, statistics, clear,
  };
}
function percentile(value) {
  if ((typeof value !== "number" && typeof value !== "string") || (typeof value === "string" && !value.trim())) return null;
  const number = Number(value);
  return Number.isFinite(number) && number >= 0 && number <= 100 ? number : null;
}

module.exports = { createSubmissionHistory };
