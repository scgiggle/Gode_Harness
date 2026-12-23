// The renderer can list/open/delete saved sessions, send a turn, or cancel its own request.
// Model credentials remain in Java; the local bridge token never crosses IPC.
const { problemContext } = require("./problem-context.cjs");
function createLoopChat({ port, token, resolveConnection, onEvent, learning, editor, onLearningChanged = () => {} }) {
  const active = new Map();
  let disposed = false;
  function uuid(value) {
    if (
      typeof value !== "string" ||
      !/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/.test(
        value,
      )
    )
      throw new Error("会话标识格式错误");
    return value;
  }
  function text(value, max, required = false) {
    if (
      typeof value !== "string" ||
      value.length > max ||
      (required && !value.trim())
    )
      throw new Error("消息为空或过长，请减少附带内容");
    return value;
  }
  async function fetchRoute(route, body, signal, pinnedConnection) {
    const connection = pinnedConnection || (resolveConnection
      ? await resolveConnection()
      : { chatPort: port, token });
    const servicePort = connection.chatPort;
    const serviceToken = connection.token;
    if (
      !Number.isInteger(servicePort) ||
      servicePort < 1024 ||
      servicePort > 65535 ||
      !/^[a-zA-Z0-9_-]{32,128}$/.test(serviceToken || "")
    )
      throw new Error("本地服务连接信息无效，请重新启动应用和后端");
    let response;
    try {
      response = await fetch(
        `http://127.0.0.1:${servicePort}/api/chat/${route}`,
        {
          method: "POST",
          headers: {
            "Content-Type": "application/json",
            Authorization: "Bearer " + serviceToken,
          },
          body: JSON.stringify(body),
          signal,
        },
      );
    } catch {
      throw new Error(
        "聊天服务未连接，请重新启动应用或检查后端连接",
      );
    }
    if (!response.ok) {
      const messages = {
        400: route === "question" ? "回答无效或问题已结束，请检查所有问题的选项和填写内容"
          : route === "steer" ? "补充消息无效或已发送，请核对记录" : "会话无法打开，请检查日志或新建对话",
        403: "聊天服务认证不匹配，请重新启动应用和后端",
        404: "聊天接口尚未更新，请更新应用和后端后重试",
        409: route === "steer" ? "本轮已结束或进入收尾，请核对记录后重新发送补充内容" : "上一轮仍在执行或会话尚未打开，请稍后重试",
        413: "消息过长，请减少附带内容",
      };
      await response.body?.cancel();
      throw new Error(
        messages[response.status] || "Java Loop 执行失败，请检查服务终端",
      );
    }
    return response;
  }
  async function cancel(requestId) {
    const task = active.get(requestId);
    if (!task) return { ok: true };
    task.cancelled = true;
    for (const job of task.desktopControllers.values()) job.abort();
    await fetchRoute("cancel", { requestId }, AbortSignal.timeout(5000), task.connection);
    return { ok: true };
  }
  return {
    async request(action, params = {}) {
      if (disposed) throw new Error("聊天连接已关闭");
      if (action === "history") {
        const offset = params.offset ?? 0;
        if (!Number.isSafeInteger(offset) || offset < 0 || offset > 2147483647)
          throw new Error("历史分页参数错误");
        const response = await fetchRoute(
          "history",
          { offset },
          AbortSignal.timeout(30000),
        );
        return response.json();
      }
      if (action === "open") {
        const sessionId = params.sessionId ? uuid(params.sessionId) : undefined;
        const response = await fetchRoute(
          "open",
          { sessionId },
          AbortSignal.timeout(15000),
        );
        return response.json();
      }
      if (action === "delete") {
        const sessionId = uuid(params.sessionId);
        const response = await fetchRoute(
          "delete",
          { sessionId },
          AbortSignal.timeout(15000),
        );
        return response.json();
      }
      if (action === "steer") {
        const requestId = uuid(params.requestId), sessionId = uuid(params.sessionId), messageId = uuid(params.messageId);
        const task = active.get(requestId);
        if (!task || !task.connection || task.sessionId !== sessionId || task.cancelled) throw new Error("本轮已结束或正在停止，请重新发送");
        const response = await fetchRoute("steer", { requestId, sessionId, messageId,
          text: text(params.text, 32000, true), context: text(params.context || "", 180000),
          problemContext: problemContext(params.problemContext) }, AbortSignal.timeout(15000), task.connection);
        return response.json();
      }
      if (action === "question") {
        const requestId = uuid(params.requestId), sessionId = uuid(params.sessionId), questionId = uuid(params.questionId);
        const task = active.get(requestId);
        if (!task || task.sessionId !== sessionId || task.cancelled || !task.questions.has(questionId) || task.answering.has(questionId))
          throw new Error("问题已结束或不属于当前请求");
        if (!params.answer || !["ANSWERED", "SKIPPED"].includes(params.answer.status) || !Array.isArray(params.answer.answers)
            || params.answer.answers.length > 3 || JSON.stringify(params.answer).length > 20000) throw new Error("答复格式错误");
        task.answering.add(questionId);
        try {
          const response = await fetchRoute("question", { requestId, sessionId, questionId, answer: params.answer },
            AbortSignal.timeout(10000), task.connection);
          return response.json();
        } finally { task.answering.delete(questionId); }
      }
      if (action === "approval") {
        const requestId = uuid(params.requestId), sessionId = uuid(params.sessionId), approvalId = uuid(params.approvalId);
        const task = active.get(requestId);
        if (typeof params.allow !== "boolean" || !task || task.sessionId !== sessionId || task.cancelled
            || !task.approvals.has(approvalId) || task.answering.has(approvalId)) throw new Error("审批已结束或不属于当前请求");
        task.answering.add(approvalId);
        try {
          const response = await fetchRoute("approval", { requestId, sessionId, approvalId, allow: params.allow },
            AbortSignal.timeout(10000), task.connection);
          return response.json();
        } finally { task.answering.delete(approvalId); }
      }
      if (action === "cancel") return cancel(uuid(params.requestId));
      if (action !== "send") throw new Error("不支持的聊天操作");
      const requestId = uuid(params.requestId),
        sessionId = uuid(params.sessionId);
      const question = text(params.text, 32000, true),
        context = text(params.context || "", 180000);
      const snapshot = problemContext(params.problemContext);
      if (active.size) throw new Error("上一轮仍在执行，请等待停止完成");
      const controller = new AbortController();
      const task = { controller, sessionId, cancelled: false, jobs: new Set(), desktopControllers: new Map(), approvals: new Set(), questions: new Set(), answering: new Set(), connection: null };
      active.set(requestId, task);
      let headerTimer = setTimeout(() => controller.abort(), 15000);
      try {
        const lease = learning?.capture() ?? { owner: "local" };
        const connection = resolveConnection ? await resolveConnection() : { chatPort: port, token };
        task.connection = connection;
        const desktopTasks = new Set();
        function editorTool(event) {
          if (!editor || event.sessionId !== sessionId || desktopTasks.has(event.taskId) || desktopTasks.size >= 64)
            throw new Error("编辑器工具请求不匹配或重复");
          uuid(event.taskId); desktopTasks.add(event.taskId);
          const toolController = new AbortController();
          task.desktopControllers.set(event.taskId, toolController);
          const job = (async () => {
            let result, error, errorCode, ok = false;
            try {
              if (task.cancelled || disposed) throw Object.assign(new Error("本轮已停止"), { code: "TOOL_ABORTED" });
              result = await editor.execute(event, toolController.signal); ok = true;
            } catch (failure) {
              error = String(failure?.message || "编辑器操作失败").slice(0, 2000);
              errorCode = /^[A-Z][A-Z0-9_]{0,99}$/.test(failure?.code || "") ? failure.code : "EDITOR_OPERATION_FAILED";
            } finally { task.desktopControllers.delete(event.taskId); }
            if (!disposed) await fetchRoute("editor-tool-result",
              { requestId, sessionId, taskId: event.taskId, ok, result, error, errorCode }, AbortSignal.timeout(10000), connection);
          })().catch(() => { /* Java 通过期限结算，不重试代码修改。 */ });
          task.jobs.add(job); void job.finally(() => task.jobs.delete(job));
        }
        function desktopTool(event) {
          if (!learning || event.sessionId !== sessionId || desktopTasks.has(event.taskId) || desktopTasks.size >= 64)
            throw new Error("桌面工具请求不匹配或重复");
          uuid(event.taskId); desktopTasks.add(event.taskId);
          const toolController = new AbortController();
          task.desktopControllers.set(event.taskId, toolController);
          const job = (async () => {
            let result, error, errorCode, ok = false;
            try {
              if (task.cancelled || disposed) throw new Error("本轮已停止，未发起桌面操作");
              result = await learning.execute(event, lease, toolController.signal); ok = true;
            } catch (failure) {
              error = String(failure?.message || "桌面学习操作失败").slice(0, 2000);
              errorCode = failure?.code === "TOOL_OUTCOME_UNKNOWN" ? "TOOL_OUTCOME_UNKNOWN"
                : failure?.code === "TOOL_TIMEOUT" ? "TOOL_TIMEOUT"
                : toolController.signal.aborted ? "TOOL_ABORTED" : "NOTES_OPERATION_FAILED";
            } finally { task.desktopControllers.delete(event.taskId); }
            // 取消后仍回传结算；不能丢弃已经发生的写入结果。
            if (!disposed) await fetchRoute("desktop-tool-result",
              { requestId, sessionId, taskId: event.taskId, ok, result, error, errorCode }, AbortSignal.timeout(10000), connection);
          })().catch(() => { /* Java 将收到超时/取消结果，不重复发起写入。 */ });
          task.jobs.add(job); void job.finally(() => task.jobs.delete(job));
        }
        const response = await fetchRoute(
          "turn",
          { requestId, sessionId, text: question, context, problemContext: snapshot, learningOwner: lease.owner },
          controller.signal,
          connection,
        );
        clearTimeout(headerTimer);
        if (task.cancelled) await cancel(requestId);
        if (
          !response.headers
            .get("content-type")
            ?.startsWith("application/x-ndjson")
        )
          throw new Error("聊天服务返回格式错误");
        const decoder = new TextDecoder("utf-8", { fatal: true });
        let buffer = "",
          terminal = false;
        let completion;
        for await (const chunk of response.body) {
          buffer += decoder.decode(chunk, { stream: true });
          if (buffer.length > 4 * 1024 * 1024)
            throw new Error("聊天数据超过限制");
          let end;
          while ((end = buffer.indexOf("\n")) >= 0) {
            const line = buffer.slice(0, end);
            buffer = buffer.slice(end + 1);
            if (!line.trim()) continue;
            const event = JSON.parse(line);
            if (event.requestId !== requestId || terminal)
              throw new Error("聊天事件顺序错误");
            if (event.type === "approval") {
              const id = uuid(event.approval?.request?.id);
              if (event.approval.outcome === null) task.approvals.add(id);
              else task.approvals.delete(id);
            }
            if (event.type === "question") {
              const id = uuid(event.question?.request?.id);
              if (event.question.answer === null) task.questions.add(id);
              else task.questions.delete(id);
            }
            if (event.type === "desktop-tool") { desktopTool(event); continue; }
            if (event.type === "editor-tool") { editorTool(event); continue; }
            if (event.type === "desktop-tool-cancel" || event.type === "editor-tool-cancel") {
              if (event.sessionId !== sessionId) throw new Error("桌面工具取消请求不匹配");
              task.desktopControllers.get(event.taskId)?.abort(); continue;
            }
            if (event.type === "learning-changed") {
              const kind = event.kind ?? "mistakes";
              if (["mistakes", "notes", "memories"].includes(kind)) onLearningChanged({ kind, owner: lease.owner });
              continue;
            }
            if (event.type === "done" || event.type === "error") {
              terminal = true;
              completion = event;
            }
            if (event.type !== "heartbeat" && !disposed) onEvent(event);
          }
        }
        buffer += decoder.decode();
        if (buffer.trim() || !terminal)
          throw new Error("聊天连接中断，请重新打开会话以核对已保存的内容");
        return { ok: true, completion };
      } finally {
        clearTimeout(headerTimer);
        for (const job of task.desktopControllers.values()) job.abort();
        editor?.end(requestId);
        controller.abort();
        active.delete(requestId);
      }
    },
    dispose() {
      disposed = true;
      for (const [requestId, task] of active) {
        void cancel(requestId)
          .catch(() => {})
          .finally(() => task.controller.abort());
      }
    },
    cancelActive() {
      for (const requestId of active.keys())
        void cancel(requestId).catch(() => {});
    },
  };
}
module.exports = { createLoopChat };
