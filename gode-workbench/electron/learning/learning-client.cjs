// 桌面学习适配：账号来自主进程，模型和渲染页面均不能替换归属或读取 Cookie。
function createLearningClient({ resolveConnection, account, onChange = () => {} }) {
  function capture() {
    const identity = account.learningIdentity();
    return identity ? { ...identity, owner: "leetcode:" + identity.slug } : { owner: "local" };
  }
  function same(lease) {
    const now = capture();
    if (now.owner !== lease.owner || now.generation !== lease.generation) throw new Error("力扣账号已变化，请重新执行学习操作");
  }
  async function request(action, params = {}) {
    if (!new Set(["list", "get", "save", "status", "delete"]).has(action)) throw new Error("不支持的错题操作");
    const lease = capture();
    if (params.owner !== lease.owner) throw new Error("错题账号已变化，请刷新后重试");
    const connection = await resolveConnection(); same(lease);
    let response, result;
    try {
      response = await fetch(`http://127.0.0.1:${connection.chatPort}/api/chat/mistakes/${action}`, {
      method: "POST", headers: { Authorization: "Bearer " + connection.token, "Content-Type": "application/json" },
      body: JSON.stringify({ ...params, owner: lease.owner }), signal: AbortSignal.timeout(15000), redirect: "error",
      });
      result = await response.json();
    } catch {
      throw new Error(["save", "status", "delete"].includes(action)
        ? "错题写入结果未确认，请刷新核对；相同草稿重试会复用保存编号，不重复追加复盘"
        : "读取错题本失败或超时，请检查 Java 后端连接");
    }
    same(lease);
    if (!response.ok) throw new Error(response.status === 404 ? "请更新应用和后端，以启用错题本" : result.error || "错题本请求失败");
    if (["save", "status", "delete"].includes(action)) onChange({ kind: "mistakes", owner: lease.owner });
    return result;
  }
  async function execute(frame, lease, signal) {
    same(lease);
    signal?.throwIfAborted();
    if (frame.operation === "practice_progress") {
      const slugs = frame.arguments?.problemSlugs;
      if (!Array.isArray(slugs) || slugs.length > 24 || slugs.some(slug => typeof slug !== "string" || !/^[a-zA-Z0-9-]{1,180}$/.test(slug))
          || Object.keys(frame.arguments).some(key => key !== "problemSlugs")) throw new Error("推荐题目列表错误");
      const result = lease.slug ? account.practiceProgress(slugs) : { signedIn: false, complete: false, updatedAt: null, statuses: {} };
      same(lease);
      return result;
    }
    if (frame.operation !== "leetcode_notes" || !lease.slug) throw new Error("请先登录力扣账号后再操作个人笔记");
    const args = frame.arguments;
    if (!args || typeof args !== "object" || !["list", "save"].includes(args.action)) throw new Error("不支持的笔记工具操作");
    signal?.throwIfAborted();
    const result = await account.note(args.action, { ...args, accountSlug: lease.slug }, signal);
    same(lease);
    if (args.action === "save" && result.status === "saved") onChange({ kind: "notes", owner: lease.owner, problemSlug: args.problemSlug });
    return result;
  }
  async function coach(action, params = {}) {
    if (!new Set(["review", "recommend", "memories", "forget", "clear-memory", "suggestions"]).has(action)) throw new Error("不支持的学习操作");
    const lease = capture();
    if (params.owner !== lease.owner) throw new Error("学习账号已变化，请刷新后重试");
    const connection = await resolveConnection(); same(lease);
    let response, result;
    try {
      response = await fetch(`http://127.0.0.1:${connection.chatPort}/api/chat/learning/${action}`, {
        method: "POST", headers: { Authorization: "Bearer " + connection.token, "Content-Type": "application/json" },
        body: JSON.stringify({ ...params, owner: lease.owner }),
        signal: AbortSignal.timeout(action === "review" || action === "suggestions" ? 45000 : 15000), redirect: "error",
      });
      result = await response.json();
    } catch { throw new Error("学习服务请求失败或超时，请检查后端连接后重试"); }
    same(lease);
    if (!response.ok) throw new Error(result.error || "学习服务暂不可用");
    return result;
  }
  return { capture, request, execute, coach };
}
module.exports = { createLearningClient };
