// Only the trusted workbench renderer can answer these request-scoped editor tasks.
// No filesystem access; originals are taken from an actual read in this chat request.
function createEditorBridge(send) {
  const pending = new Map(), observed = new Map();
  let disposed = false;
  const uuid = value => typeof value === "string" && /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/.test(value);
  const string = (value, max, empty = false) => typeof value === "string" && value.length <= max && !value.includes("\0") && (empty || !!value.trim());
  const fail = (code, message) => Object.assign(new Error(message), { code });
  function cancel(task) {
    if (!pending.has(task.event.taskId) || task.cancelling) return;
    task.cancelling = true;
    try { send({ type: "cancel", taskId: task.event.taskId, requestId: task.event.requestId, sessionId: task.event.sessionId }); }
    catch { /* Grace below accounts for a disconnected renderer. */ }
    task.grace = setTimeout(() => task.reject(fail(task.proposal ? "TOOL_OUTCOME_UNKNOWN" : "TOOL_ABORTED",
      task.proposal ? "桌面未确认修改结果，请读取当前代码核对。" : "编辑器读取已停止。")), 1800);
  }
  return {
    async execute(event, signal) {
      if (disposed || !uuid(event.taskId) || !uuid(event.requestId) || !uuid(event.sessionId)
          || !["read_editor", "propose_editor_edit"].includes(event.operation) || pending.has(event.taskId))
        throw fail("EDITOR_INVALID_REQUEST", "编辑器请求不匹配或重复");
      if (signal.aborted) throw fail("TOOL_ABORTED", "本轮已停止，未操作编辑器");
      const args = event.arguments;
      if (!args || typeof args !== "object" || Array.isArray(args)) throw fail("EDITOR_INVALID_REQUEST", "编辑器参数无效");
      const proposal = event.operation === "propose_editor_edit";
      const scope = `${event.sessionId}:${event.requestId}`;
      let base;
      if (proposal) {
        if (Object.keys(args).length !== 4 || !string(args.documentId, 200) || !string(args.baseVersion, 200)
            || !string(args.content, 200000, true) || !string(args.summary, 200))
          throw fail("EDITOR_INVALID_REQUEST", "修改建议参数无效");
        base = observed.get(scope)?.get(`${args.documentId}:${args.baseVersion}`);
        if (!base || !base.editable) throw fail("EDITOR_VERSION_CONFLICT", "请先在本轮调用 read_editor，使用实际读取到的文档和版本。");
      } else if (Object.keys(args).length) throw fail("EDITOR_INVALID_REQUEST", "读取编辑器不接受路径或其他参数");
      return new Promise((resolve, reject) => {
        const task = { event, proposal, scope, signal, resolve, reject, cancelling: false };
        const finish = (value, failure) => {
          if (!pending.delete(event.taskId)) return;
          clearTimeout(task.timer); clearTimeout(task.grace); signal.removeEventListener("abort", task.abort);
          if (failure) reject(failure); else resolve(value);
        };
        task.resolve = value => finish(value); task.reject = error => finish(undefined, error);
        task.abort = () => cancel(task);
        pending.set(event.taskId, task);
        signal.addEventListener("abort", task.abort, { once: true });
        task.timer = setTimeout(task.abort, proposal ? 600000 : 15000);
        try { send({ type: "request", taskId: event.taskId, requestId: event.requestId, sessionId: event.sessionId,
          operation: event.operation, arguments: args, ...(base ? { base } : {}) }); }
        catch { task.reject(fail("EDITOR_UNAVAILABLE", "编辑器页面未连接")); }
      });
    },
    reply(reply) {
      const task = pending.get(reply?.taskId);
      if (!task || reply.requestId !== task.event.requestId || reply.sessionId !== task.event.sessionId) return { ok: false };
      if (reply.ok === false) {
        const allowed = new Set(["EDITOR_UNAVAILABLE", "EDITOR_VERSION_CONFLICT", "EDITOR_STORAGE_FAILED", "EDITOR_OPERATION_FAILED", "TOOL_OUTCOME_UNKNOWN", "TOOL_ABORTED"]);
        task.reject(fail(allowed.has(reply.code) ? reply.code : "EDITOR_OPERATION_FAILED", string(reply.error, 1000) ? reply.error : "编辑器操作失败"));
        return { ok: true };
      }
      const result = reply.result;
      if (reply.ok !== true || !result || typeof result !== "object") throw new Error("编辑器结果格式无效");
      if (!task.proposal) {
        if (result.status !== "read" || !string(result.documentId, 200) || !string(result.baseVersion, 200)
            || !string(result.content, 200000, true) || !string(result.problemSlug, 180)
            || !string(result.title, 300) || typeof result.language !== "string" || !/^[a-z][a-z0-9_+-]{0,49}$/.test(result.language) || typeof result.editable !== "boolean")
          throw new Error("编辑器快照格式无效");
        let versions = observed.get(task.scope);
        if (!versions) observed.set(task.scope, versions = new Map());
        versions.set(`${result.documentId}:${result.baseVersion}`, structuredClone(result));
        while (versions.size > 16) versions.delete(versions.keys().next().value);
      } else if (!["applied", "rejected", "cancelled", "conflict", "unchanged"].includes(result.status)
          || result.documentId !== task.event.arguments.documentId || !string(result.message, 1000)
          || (result.status === "applied" && !string(result.baseVersion, 200))) {
        throw new Error("编辑器修改结果格式无效");
      }
      task.resolve(result);
      return { ok: true };
    },
    end(requestId) {
      for (const [scope] of observed) if (scope.endsWith(`:${requestId}`)) observed.delete(scope);
      for (const task of pending.values()) if (task.event.requestId === requestId) cancel(task);
    },
    dispose() {
      disposed = true;
      for (const task of pending.values()) task.reject(fail(task.proposal ? "TOOL_OUTCOME_UNKNOWN" : "EDITOR_UNAVAILABLE", "编辑器连接已关闭，请核对当前代码。"));
      observed.clear();
    },
  };
}
module.exports = { createEditorBridge };
