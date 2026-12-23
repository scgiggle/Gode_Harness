// 明确重建允许字段，renderer 不能通过快照把额外 IPC 数据透传到 Java。
function problemContext(value) {
  if (value === undefined) return undefined;
  const object = (v, fields) => {
    if (!v || typeof v !== "object" || Array.isArray(v) || Object.keys(v).some(k => !fields.includes(k)))
      throw new Error("题目上下文格式无效");
  };
  const string = (v, max, required = true) => {
    if (typeof v !== "string" || v.length > max || (required && !v.trim())) throw new Error("题目上下文为空或过长");
    return v;
  };
  object(value, ["problem", "includeCode", "code"]);
  if (typeof value.includeCode !== "boolean" || value.problem === undefined || value.code === undefined)
    throw new Error("题目上下文格式无效");
  let problem = null, code = null;
  if (value.problem !== null) {
    object(value.problem, ["slug", "text"]);
    problem = { slug: string(value.problem.slug, 200), text: string(value.problem.text, 180000) };
  }
  if (value.code !== null) {
    object(value.code, ["language", "text"]);
    code = { language: string(value.code.language, 50), text: string(value.code.text, 180000, false) };
  }
  if ((value.includeCode && (!problem || !code)) || (!value.includeCode && code)) throw new Error("附带代码选择与快照不一致");
  if ((problem?.slug.length ?? 0) + (problem?.text.length ?? 0) + (code?.language.length ?? 0) + (code?.text.length ?? 0) > 180000)
    throw new Error("题目和代码过长");
  return { problem, includeCode: value.includeCode, code };
}
module.exports = { problemContext };
