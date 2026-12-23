/** 工具执行的页面投影，与模型调用协议分开。 */
export type ToolStatus = "running" | "success" | "error" | "cancelled" | "unknown" | "skipped" | "interrupted" | "blocked";

export interface ToolActivity {
  name?: string;
  arguments?: string;
  result?: string;
  errorCode?: string;
  startedAt?: number;
  durationMs?: number;
  action?: string;
  target?: string;
  status?: ToolStatus;
}

export function toolPresentation(name: string, rawArguments?: string, metadata?: ToolActivity) {
  let args: Record<string, unknown> = {};
  try { args = JSON.parse(rawArguments || "{}"); } catch { /* 兼容旧日志或截断预览。 */ }
  const action = metadata?.action || (typeof args?.action === "string" ? args.action : "");
  if (name === "fork_agent") {
    return { title: "派发 Fork 子 Agent", target: typeof args?.profile === "string" ? args.profile : "", group: "子 Agent 协作" };
  }
  if (name === "structured_output") {
    return { title: "提交结构化结果", target: "", group: "子 Agent 协作" };
  }
  const labels: Record<string, Record<string, string>> = {
    subagent: { spawn: "派发子 Agent", wait: "等待子任务", list: "查看子任务", send: "继续子任务", cancel: "取消子任务" },
    leetcode_notes: { describe: "查看笔记能力", list: "读取力扣笔记", save: "保存力扣笔记" },
    mistake_book: { list: "查询错题本", get: "读取错题复盘", save: "保存错题复盘", start_review: "开始复习", mark_unmastered: "标记未掌握", mark_mastered: "标记已掌握", delete: "删除错题" },
    write_skill: { get: "读取 Skill 文件", save: "保存 Skill 文件" },
  };
  const group = name === "subagent" ? "子 Agent 协作" : name === "ask_user_question" ? "询问用户" : name === "leetcode_notes" ? "力扣笔记" : name === "mistake_book" ? "错题本" : name === "read_tool_result" ? "读取工具结果" : name === "todo_write" ? "更新任务清单" : name === "skill" ? "加载 Skill" : name === "read_skill_resource" ? "读取 Skill 参考资料" : name === "write_skill" ? "Skill 文件" : name === "session_search" ? "搜索历史会话" : name === "session_event_read" ? "读取历史事件" : name === "read_editor" ? "读取当前代码" : name === "propose_editor_edit" ? "确认代码修改" : name;
  const draft = args?.draft as Record<string, unknown> | undefined;
  const target = metadata?.target || (name === "subagent" ? args?.profile || args?.taskId : undefined) || args?.problemSlug || draft?.title || draft?.problemSlug || args?.keyword || (name === "propose_editor_edit" ? args?.summary : name === "session_search" ? args?.query : name === "session_event_read" ? `${args?.sessionId ?? ""} · #${args?.seq ?? ""}` : undefined) || ((name === "skill" || name === "read_skill_resource" || name === "write_skill") ? args?.name : undefined);
  return { title: labels[name]?.[action] || group, target: typeof target === "string" ? target : "", group };
}

export function formatToolDuration(ms: number) {
  if (ms < 1000) return `${Math.max(0, Math.round(ms))} ms`;
  if (ms < 60000) return `${(ms / 1000).toFixed(1)} 秒`;
  return `${Math.floor(ms / 60000)} 分 ${Math.floor((ms % 60000) / 1000)} 秒`;
}
