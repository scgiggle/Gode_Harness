/** 仅主窗口可信页面可调用；模型凭据不写入浏览器存储或日志。 */
function createModelSettings(resolveConnection) {
  return async function request(action, params = {}) {
    if (!["get", "save", "models", "test"].includes(action)
      || !params || typeof params !== "object" || Array.isArray(params))
      throw new Error("模型设置请求无效");
    const allowed = new Set(["endpoint", "apiKey", "model", "maxTokens", "contextWindow",
      "reasoningEffort", "compactionEnabled", "maxTokensField", "includeUsage", "timeoutSeconds"]);
    if (Object.keys(params).some(key => !allowed.has(key)) || (action === "get" && Object.keys(params).length))
      throw new Error("模型设置参数无效");
    const body = JSON.stringify(params);
    if (body.length > 20000) throw new Error("模型配置过长");
    const connection = await resolveConnection();
    let response;
    try {
      response = await fetch(`http://127.0.0.1:${connection.chatPort}/api/chat/model-settings/${action}`, {
        method: "POST", headers: { "Content-Type": "application/json", Authorization: "Bearer " + connection.token },
        body, signal: AbortSignal.timeout(40000), redirect: "error",
      });
    } catch { throw new Error("模型设置服务未连接或请求超时，请重新启动应用或检查后端连接"); }
    if (response.status === 404) throw new Error("请重启新版 Java 后端以使用模型设置");
    const result = await response.json();
    if (!response.ok) throw new Error(result.error || "模型设置请求失败");
    return result;
  };
}
module.exports = { createModelSettings };
