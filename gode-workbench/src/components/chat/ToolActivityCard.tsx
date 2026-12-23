import { useEffect, useState } from "react";
import { Check, ChevronRight, CircleHelp, CircleX, LoaderCircle, Pause, ShieldX } from "lucide-react";
import type { LoopChatMessage } from "../../lib/useLoopChat";
import { formatToolDuration, toolPresentation } from "../../lib/chat/toolActivity";

const statusLabels = {
  running: "执行中", success: "已完成", error: "失败", cancelled: "已取消",
  unknown: "结果待核实", skipped: "未执行", interrupted: "执行未收尾", blocked: "已拦截",
};

/** 真实工具事件驱动的卡片；参数和结果按纯文本显示，不执行工具返回的 HTML。 */
export function ToolActivityCard({ message }: { message: LoopChatMessage }) {
  const status = message.status || "success";
  const statusLabel = message.errorCode === "TOOL_TIMEOUT" ? "已超时" : statusLabels[status];
  const [now, setNow] = useState(Date.now);
  useEffect(() => {
    if (status !== "running") return;
    setNow(Date.now());
    const timer = window.setInterval(() => setNow(Date.now()), 250);
    return () => window.clearInterval(timer);
  }, [status, message.startedAt]);
  const name = message.name || message.text;
  const { title, target } = toolPresentation(name, message.arguments, message);
  const Icon = status === "running" ? LoaderCircle : status === "success" ? Check
    : status === "blocked" ? ShieldX : status === "error" ? CircleX : status === "cancelled" || status === "skipped" ? Pause : CircleHelp;
  const duration = status === "running" && message.startedAt ? Math.max(0, now - message.startedAt) : message.durationMs;
  return (
    <details className={`tool-activity ${status}`}>
      <summary aria-label={`${title}，${statusLabel}`} title={statusLabel}>
        <ChevronRight size={11} className="tool-activity-chevron" />
        <span className="tool-activity-state" aria-hidden="true"><Icon size={13} className={status === "running" ? "tool-activity-spinner" : undefined} /></span>
        <span className="tool-activity-heading">{title}</span>
        {status !== "success" && <span className="tool-activity-status-label">{statusLabel}</span>}
        {duration !== undefined && <span className="tool-activity-meta" aria-live="off">{formatToolDuration(duration)}</span>}
      </summary>
      <div className="tool-activity-details">
        <div className="tool-activity-context"><code>{name}</code>{target && <span>{target}</span>}</div>
        {message.arguments && <section><h4>调用参数</h4><pre>{message.arguments}</pre></section>}
        {message.result !== undefined && <section><h4>{status === "error" ? "错误信息" : "返回结果"}{message.errorCode && <code>{message.errorCode}</code>}</h4><pre>{message.result || "（空结果）"}</pre></section>}
        {status === "running" && <p>正在等待工具返回…</p>}
        {status === "unknown" && <p>操作可能已经生效，请先核实，不要直接重复写入。</p>}
        {status === "interrupted" && <p>日志没有记录最终结果，操作是否生效需要核实。</p>}
        {!message.arguments && message.result === undefined && status !== "running" && status !== "interrupted" && <p>这条历史记录没有详细执行信息。</p>}
      </div>
    </details>
  );
}
