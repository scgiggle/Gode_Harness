const LANGUAGES = { java: "java", python: "python3", javascript: "javascript" };
const { createSubmissionHistory } = require("./leetcode-submission-history.cjs");
const { collectRecentProgress } = require("./leetcode-progress.cjs");
const { createRecentProblemProgressResolver } = require("./leetcode-progress-identities.cjs");
const {
  STATISTICS_QUERY,
  normalizeStatistics,
} = require("./leetcode-submission-statistics.cjs");
const QUESTION_QUERY = `query submissionQuestion($slug: String!) {
  question(titleSlug: $slug) { questionId title titleSlug sampleTestCase exampleTestcaseList codeSnippets { langSlug } }
}`;
const STATUS = {
  10: "通过",
  11: "答案错误",
  12: "超出内存限制",
  13: "超出输出限制",
  14: "超出时间限制",
  15: "运行错误",
  16: "力扣判题服务异常",
  20: "编译错误",
  21: "判题失败",
};

// interpret_id 使用 runcode_<时间戳>.<小数> 等格式；只允许安全的单个 URL 路径段。
function validExecutionId(value, kind) {
  return (
    typeof value === "string" &&
    (kind === "run"
      ? value.length <= 100 &&
        /^[a-zA-Z0-9_-]+(?:\.[a-zA-Z0-9_-]+)*$/.test(value)
      : /^[1-9]\d{0,19}$/.test(value))
  );
}

// 仅主进程访问力扣；不接收任意 URL，不返回 Cookie，不自动重试提交 POST。
function createLeetcodeSubmissions({
  accountSession,
  verifyAccount,
  currentAccount,
  confirmAccount = async () => {},
  resolveProblemTitles,
  onJudged = () => {},
  onAccessError = () => {},
}) {
  const tickets = new Map();
  const controllers = new Set();
  let submitting = false,
    disposed = false,
    cooldownUntil = 0;
  const sameAccount = (identity) => {
    const current = currentAccount();
    if (
      disposed ||
      !current ||
      current.slug !== identity.slug ||
      current.generation !== identity.generation
    )
      throw new Error("力扣账号已变化，请确认登录账号后重新查询");
  };
  function available() {
    if (disposed) throw new Error("力扣提交服务已关闭");
    if (Date.now() < cooldownUntil)
      throw new Error("力扣请求过于频繁，请稍后查询；不要重复提交代码");
  }
  function pauseRequests(response) {
    const retry = response.headers.get("retry-after");
    const milliseconds = retry && /^\d+$/.test(retry)
      ? Number(retry) * 1000 : Date.parse(retry || "") - Date.now();
    cooldownUntil = Date.now() + Math.max(60000,
      Number.isFinite(milliseconds) ? Math.min(milliseconds, 86400000) : 0);
    return cooldownUntil;
  }
  async function requestJson(
    route,
    identity,
    {
      body,
      referer,
      isSubmission = false,
      operation: operationName,
      timeout = 25000,
      signal,
    } = {},
  ) {
    available();
    sameAccount(identity);
    const abort = new AbortController();
    controllers.add(abort);
    let sent = false;
    try {
      const csrf = (
        await accountSession.cookies.get({
          url: "https://leetcode.cn/",
          name: "csrftoken",
        })
      )[0]?.value;
      sameAccount(identity);
      if (body && !csrf)
        throw new Error("力扣登录验证信息不完整，请打开登录窗口完成验证后重试");
      sent = true;
      const response = await accountSession.fetch(
        `https://leetcode.cn${route}`,
        {
          method: body ? "POST" : "GET",
          credentials: "include",
          redirect: "error",
          headers: {
            Accept: "application/json",
            Origin: "https://leetcode.cn",
            Referer: referer || "https://leetcode.cn/problemset/",
            ...(body ? { "Content-Type": "application/json" } : {}),
            ...(csrf ? { "x-csrftoken": csrf } : {}),
          },
          ...(body ? { body: JSON.stringify(body) } : {}),
          signal: AbortSignal.any([abort.signal, AbortSignal.timeout(timeout), ...(signal ? [signal] : [])]),
        },
      );
      const operation = isSubmission
        ? "submit"
        : route.endsWith("/interpret_solution/")
          ? "run"
          : route === "/graphql/"
            ? "question"
            : "judge";
      console.info(
        `[leetcode-submission] ${operationName || operation} HTTP=${response.status}`,
      );
      sameAccount(identity);
      if (response.status === 401 || response.status === 403) {
        const message =
          response.status === 401
            ? "力扣登录已过期，请重新登录"
            : "力扣拒绝请求，请打开力扣登录窗口完成验证后重试";
        onAccessError(message, response.status, identity,
          response.status === 403 ? pauseRequests(response) : 0);
        throw Object.assign(new Error(message), { status: response.status });
      }
      if (response.status === 429) {
        onAccessError("力扣请求过于频繁，请稍后重试", 429, identity, pauseRequests(response));
        throw Object.assign(new Error("力扣请求过于频繁，请稍后重试"), { status: 429 });
      }
      if (!response.ok) throw new Error(`力扣接口 HTTP ${response.status}`);
      const text = await response.text();
      sameAccount(identity);
      if (text.length > 2_000_000) throw new Error("力扣返回内容过大");
      let data;
      try {
        data = JSON.parse(text);
      } catch {
        throw new Error("力扣返回了非 JSON 内容，可能需要登录验证");
      }
      if (!data || typeof data !== "object" || Array.isArray(data))
        throw new Error("力扣接口返回格式异常");
      // GraphQL 也可能 HTTP 200 + errors 表示限流，不能当成正常或不完整响应继续补查。
      if (Array.isArray(data.errors) && data.errors.some(error => /超出访问限制|访问过于频繁|请求过于频繁|too many requests|rate.?limit|throttl/i.test(String(error?.message || "")))) {
        const message = "力扣访问限流，请稍后重试";
        onAccessError(message, 429, identity, pauseRequests(response));
        throw Object.assign(new Error(message), { status: 429 });
      }
      // Cookie 在请求期间刷新时，先重新确认账号，再允许下一步提交或释放结果。
      await confirmAccount(identity);
      sameAccount(identity);
      return data;
    } catch (cause) {
      // 无响应或响应异常时服务端可能已收到 POST，提示先核对，而不是盲目重发。
      const known = /力扣|账号|返回/.test(cause.message || "");
      const message = known ? cause.message : "连接力扣失败或超时，请检查网络";
      throw Object.assign(new Error(
        message +
          (isSubmission && sent
            ? "；提交状态未确认，请先到力扣提交记录核对，避免重复提交"
            : ""),
      ), { status: cause.status });
    } finally {
      controllers.delete(abort);
    }
  }
  const clip = (value) =>
    value == null
      ? ""
      : String(Array.isArray(value) ? value.join("\n") : value).slice(0, 50000);
  const publicTicket = ({
    submissionId,
    slug,
    title,
    language,
    submittedAt,
    accountSlug,
    kind,
    caseIndex,
  }) => ({
    submissionId,
    slug,
    title,
    language,
    submittedAt,
    accountSlug,
    kind,
    ...(kind === "run" && Number.isInteger(caseIndex) ? { caseIndex } : {}),
  });
  const ticketKey = (kind, id) => `${kind}:${id}`;
  async function execute(params, kind = "submit") {
    available();
    if (submitting) throw new Error("已有代码正在发送，请勿重复点击");
    if (kind === "run" && params?.caseIndex !== undefined &&
        (!Number.isSafeInteger(params.caseIndex) || params.caseIndex < 0))
      throw new Error("测试用例编号无效，请重新选择用例");
    const { slug, language, code } = params || {};
    if (typeof slug !== "string" || !/^[a-zA-Z0-9-]{1,180}$/.test(slug))
      throw new Error("题目标识格式错误");
    if (!Object.hasOwn(LANGUAGES, language))
      throw new Error("不支持的提交语言");
    if (
      typeof code !== "string" ||
      !code.trim() ||
      Buffer.byteLength(code, "utf8") > 200000
    )
      throw new Error("提交代码不能为空，且不能超过 200KB");
    if (
      kind === "run" &&
      params.input !== undefined &&
      (typeof params.input !== "string" ||
        !params.input.trim() ||
        Buffer.byteLength(params.input, "utf8") > 100000)
    )
      throw new Error("运行输入不能为空，且不能超过 100KB");
    submitting = true;
    try {
      const expectedOwner = currentAccount()?.slug;
      console.info("[leetcode-submission] verifying-account");
      const identity = await verifyAccount();
      sameAccount(identity);
      if (expectedOwner && expectedOwner !== identity.slug)
        throw new Error("力扣账号已变化，请重新确认后再提交");
      const referer = `https://leetcode.cn/problems/${slug}/`;
      const metadata = await requestJson("/graphql/", identity, {
        referer,
        body: { query: QUESTION_QUERY, variables: { slug } },
      });
      const question = metadata.data?.question;
      if (
        metadata.errors?.length ||
        !question ||
        question.titleSlug !== slug ||
        !/^\d+$/.test(String(question.questionId))
      )
        throw new Error("无法获取力扣内部题目 ID，请确认题目可访问");
      const lang = LANGUAGES[language];
      if (!question.codeSnippets?.some((snippet) => snippet.langSlug === lang))
        throw new Error("此题不支持当前编程语言，或当前账号无权提交");
      const caseIndex = kind === "run" && params.input === undefined ? (params.caseIndex ?? 0) : undefined;
      let input;
      if (kind === "run") {
        if (params.input !== undefined) input = params.input;
        else if (Array.isArray(question.exampleTestcaseList) && question.exampleTestcaseList.length) {
          if (caseIndex >= question.exampleTestcaseList.length) throw new Error("力扣未提供所选测试用例，请刷新题目后重试");
          input = question.exampleTestcaseList[caseIndex];
        } else if (caseIndex === 0) input = question.sampleTestCase;
        else throw new Error("力扣未提供所选测试用例，请刷新题目后重试");
      }
      if (
        kind === "run" &&
        (typeof input !== "string" ||
          !input.trim() ||
          Buffer.byteLength(input, "utf8") > 100000)
      )
        throw new Error(
          "力扣未返回可运行的示例输入，请在力扣题目页查看测试用例",
        );
      const response = await requestJson(
        `/problems/${slug}/${kind === "run" ? "interpret_solution" : "submit"}/`,
        identity,
        {
          referer,
          isSubmission: kind === "submit",
          body: {
            lang,
            question_id: String(question.questionId),
            typed_code: code,
            ...(kind === "run" ? { data_input: input } : {}),
          },
        },
      );
      const submissionId = String(
        (kind === "run" ? response.interpret_id : response.submission_id) ?? "",
      );
      if (!validExecutionId(submissionId, kind)) {
        if (kind === "run") {
          const reason = [
            response.error?.message,
            response.error,
            response.message,
            response.detail,
            response.status_msg,
          ].find((value) => typeof value === "string" && value.trim());
          if (reason)
            throw new Error(
              `力扣未接受运行请求：${reason.replace(/\s+/g, " ").slice(0, 500)}`,
            );
          throw new Error(
            submissionId
              ? "力扣返回的运行编号格式无法识别（interpret_id），请检查接口返回格式"
              : "力扣运行接口未返回 interpret_id，请稍后重试",
          );
        }
        throw new Error(
          "力扣未返回提交编号；请到力扣提交记录核对后再决定是否重新提交",
        );
      }
      const ticket = {
        submissionId,
        slug,
        title: clip(question.title || slug),
        language,
        submittedAt: new Date().toISOString(),
        accountSlug: identity.slug,
        kind,
        input,
        caseIndex,
      };
      tickets.set(ticketKey(kind, submissionId), ticket);
      if (tickets.size > 100) tickets.delete(tickets.keys().next().value);
      return publicTicket(ticket);
    } finally {
      submitting = false;
    }
  }
  async function check(params) {
    available();
    const id = params?.submissionId;
    const kind = params?.kind ?? "submit";
    if (!["run", "submit"].includes(kind)) throw new Error("执行类型无效");
    if (!validExecutionId(id, kind))
      throw new Error(kind === "run" ? "运行编号格式错误" : "提交编号格式错误");
    const ticket = tickets.get(ticketKey(kind, id));
    if (!ticket)
      throw new Error("找不到本次提交，请在力扣提交记录查看；不要重复提交");
    const identity = currentAccount() || (await verifyAccount());
    sameAccount(identity);
    if (ticket.accountSlug !== identity.slug)
      throw new Error("请登录提交代码时使用的力扣账号后再查询");
    if (ticket.result)
      return { ...publicTicket(ticket), state: "done", result: ticket.result };
    if (ticket.checking) return ticket.checking;
    const task = (async () => {
      const data = await requestJson(
        `/submissions/detail/${id}/check/`,
        identity,
        { referer: `https://leetcode.cn/problems/${ticket.slug}/` },
      );
      if (["PENDING", "STARTED"].includes(data.state))
        return { ...publicTicket(ticket), state: "pending" };
      const statusCode = Number(data.status_code);
      if (
        data.state !== "SUCCESS" ||
        !Number.isInteger(statusCode) ||
        !Object.hasOwn(STATUS, statusCode)
      )
        throw new Error("力扣判题结果格式异常，请在力扣提交记录查看");
      const comparison =
        typeof data.compare_result === "string" &&
        /^[01]+$/.test(data.compare_result)
          ? data.compare_result
          : "";
      const passedCases = Number.isInteger(data.total_correct)
        ? data.total_correct
        : comparison
          ? [...comparison].filter((value) => value === "1").length
          : null;
      const totalCases = Number.isInteger(data.total_testcases)
        ? data.total_testcases
        : comparison
          ? comparison.length
          : null;
      const compared =
        Boolean(comparison) || (passedCases !== null && totalCases > 0);
      const mismatch =
        comparison.includes("0") ||
        (passedCases !== null &&
          totalCases !== null &&
          passedCases < totalCases);
      const result = {
        accepted: statusCode === 10 && (kind !== "run" || !mismatch),
        statusCode,
        status:
          kind === "run" && statusCode === 10
            ? mismatch
              ? "答案错误"
              : compared
                ? "示例通过"
                : "运行完成"
            : STATUS[statusCode],
        runtime: clip(
          data.status_runtime ??
            data.display_runtime ??
            (data.runtime != null ? `${data.runtime} ms` : ""),
        ),
        memory: clip(
          data.status_memory ??
            (Number.isFinite(data.memory)
              ? `${(data.memory / 1024).toFixed(1)} MB`
              : ""),
        ),
        passedCases,
        totalCases,
        input: clip(
          kind === "run" ? ticket.input : (data.last_testcase ?? data.input),
        ),
        output: clip(
          kind === "run"
            ? (data.code_answer ?? data.code_output)
            : data.code_output,
        ),
        expected: clip(
          kind === "run"
            ? (data.expected_code_answer ??
                data.expected_code_output ??
                data.expected_output)
            : data.expected_output,
        ),
        error: clip(
          data.full_compile_error ||
            data.compile_error ||
            data.full_runtime_error ||
            data.runtime_error,
        ),
        stdout: clip(data.std_output_list ?? data.std_output ?? data.stdout),
      };
      sameAccount(identity);
      ticket.result = result;
      ticket.percentiles = {
        runtimePercentile: data.runtime_percentile,
        memoryPercentile: data.memory_percentile,
      };
      if (
        kind === "submit" &&
        [10, 11, 12, 13, 14, 15, 20].includes(statusCode)
      ) {
        try {
          await onJudged(ticket.slug, result.accepted, identity);
        } catch {
          console.warn("[leetcode-submission] progress-cache update failed");
        }
      }
      sameAccount(identity);
      return { ...publicTicket(ticket), state: "done", result };
    })();
    ticket.checking = task;
    try {
      return await task;
    } finally {
      ticket.checking = undefined;
    }
  }
  async function statistics(params) {
    available();
    const id = params?.submissionId;
    if (!validExecutionId(id, "submit")) throw new Error("提交编号格式错误");
    const ticket = tickets.get(ticketKey("submit", id));
    if (!ticket?.result?.accepted)
      throw new Error("请在正式提交通过后查询统计");
    const identity = currentAccount() || (await verifyAccount());
    sameAccount(identity);
    if (ticket.accountSlug !== identity.slug)
      throw new Error("请登录提交代码时使用的力扣账号后再查询");
    if (ticket.statistics && !ticket.statistics.notice)
      return ticket.statistics;
    if (ticket.statisticsChecking) return ticket.statisticsChecking;
    const task = (async () => {
      const options = {
        referer: `https://leetcode.cn/submissions/detail/${id}/`,
        timeout: 12000,
      };
      const responses = await Promise.allSettled([
        requestJson("/graphql/", identity, {
          ...options,
          operation: "statistics-detail",
          body: { query: STATISTICS_QUERY, variables: { submissionId: id } },
        }),
        requestJson(`/submissions/api/runtime_distribution/${id}/`, identity, {
          ...options,
          operation: "statistics-runtime",
        }),
        requestJson(`/submissions/api/memory_distribution/${id}/`, identity, {
          ...options,
          operation: "statistics-memory",
        }),
      ]);
      sameAccount(identity);
      const value = (index) =>
        responses[index].status === "fulfilled" ? responses[index].value : null;
      const data = normalizeStatistics(
        value(0)?.data?.submissionDetail,
        value(1),
        value(2),
        ticket.percentiles,
      );
      const complete =
        data.runtimePercentile !== null &&
        data.memoryPercentile !== null &&
        data.runtimeDistribution.length > 0 &&
        data.memoryDistribution.length > 0;
      ticket.statistics = {
        ...data,
        notice: complete ? "" : "部分统计暂不可用，可稍后刷新。",
      };
      return ticket.statistics;
    })();
    ticket.statisticsChecking = task;
    try {
      return await task;
    } finally {
      ticket.statisticsChecking = undefined;
    }
  }
  const history = createSubmissionHistory({ requestJson, currentAccount, verifyAccount, sameAccount });
  return {
    // 仅账号管理器调用，不能通过 submission IPC 传入任意请求路径。
    recentProgress(identity, { since, signal, beforePage, onPage }) {
      sameAccount(identity);
      const resolver = createRecentProblemProgressResolver({
        signal,
        resolveTitles: async (titles, abort) => {
          if (!resolveProblemTitles) throw Object.assign(new Error("请先连接并同步本地题库，再快速同步进度"), { fullSyncRequired: true });
          const result = await resolveProblemTitles(titles, abort);
          sameAccount(identity);
          return result;
        },
        beforeRequest: async () => { await beforePage(); sameAccount(identity); },
        request(body) {
          return requestJson("/graphql/", identity, {
            body, signal, operation: "recent-progress-statuses", referer: "https://leetcode.cn/submissions/",
          });
        },
      });
      return collectRecentProgress({
        since, signal, onPage,
        resolveProblemProgress: rows => resolver(rows),
        async requestPage({ offset, limit, lastKey }) {
          await beforePage();
          sameAccount(identity);
          const query = new URLSearchParams({ offset: String(offset), limit: String(limit), lastkey: lastKey });
          return requestJson(`/api/submissions/?${query}`, identity, {
            operation: "recent-progress", signal,
            referer: "https://leetcode.cn/submissions/",
          });
        },
      });
    },
    request(action, params) {
      if (action === "history") return history.list(params);
      if (action === "history-detail") return history.detail(params);
      if (action === "history-statistics") return history.statistics(params);
      if (action === "submit" || action === "run")
        return execute(params, action);
      if (action === "check") return check(params);
      if (action === "statistics") return statistics(params);
      throw new Error("不支持的力扣提交操作");
    },
    cancel() {
      history.clear();
      for (const abort of controllers) abort.abort();
    },
    isActive: () => submitting || controllers.size > 0,
    dispose() {
      history.clear();
      disposed = true;
      for (const abort of controllers) abort.abort();
      tickets.clear();
    },
  };
}

module.exports = { createLeetcodeSubmissions };
