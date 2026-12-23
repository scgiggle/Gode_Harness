/** Skill 库只接受名称和受限管理动作，路径及模型凭据不传入页面。 */
function createSkillLibrary(resolveConnection) {
  return async function request(action, params = {}) {
    if (!params || typeof params !== "object" || Array.isArray(params) || !["list", "get", "enable", "disable", "remove"].includes(action))
      throw new Error("不支持的 Skill 库操作");
    const keys = Object.keys(params);
    if (action === "list" ? keys.length !== 0
      : keys.length !== 1 || keys[0] !== "name" || typeof params.name !== "string"
        || params.name.length > 64 || !/^[a-z0-9]+(?:-[a-z0-9]+)*$/.test(params.name))
      throw new Error("Skill 参数错误");
    const connection = await resolveConnection();
    let response;
    try {
      response = await fetch(`http://127.0.0.1:${connection.chatPort}/api/chat/skills/${action}`, {
        method: "POST",
        headers: { "Content-Type": "application/json", Authorization: "Bearer " + connection.token },
        body: JSON.stringify(params),
        signal: AbortSignal.timeout(15000),
      });
    } catch { throw new Error(["enable", "disable", "remove"].includes(action)
      ? "Skill 操作结果未确认，请刷新列表核对后再重试"
      : "Skill 库未连接或请求超时，请检查本地服务后刷新"); }
    if (response.status === 404) throw new Error("后端尚未提供 Skill 库，请重启新版后端");
    const result = await response.json();
    if (!response.ok) throw new Error(result.error || "Skill 库暂不可用，请重新启动应用或检查后端连接");
    return result;
  };
}
module.exports = { createSkillLibrary };
