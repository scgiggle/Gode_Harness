import { useRef, useState } from "react";
import { Check, LoaderCircle, ShieldCheck, ShieldQuestion, X } from "lucide-react";
import type { ApprovalView } from "../../lib/chat/interaction";
import { toolPresentation } from "../../lib/chat/toolActivity";

export function ApprovalCard({ approval, enabled, onAnswer }: {
  approval: ApprovalView; enabled: boolean;
  onAnswer: (id: string, allow: boolean) => Promise<boolean>;
}) {
  const [busy, setBusy] = useState(false);
  const answering = useRef(false);
  const request = approval.request;
  const waiting = approval.outcome === null;
  const { title, target } = toolPresentation(request.toolName, request.arguments);
  const label = approval.outcome === "ALLOWED_ONCE" ? "已允许本次操作"
    : approval.outcome === "REJECTED" ? "已拒绝" : approval.outcome === "CANCELLED" ? "审批已取消"
    : approval.outcome === "UNAVAILABLE" ? "审批未完成" : "等待确认";
  async function answer(allow: boolean) {
    if (answering.current || !enabled || !waiting) return;
    answering.current = true; setBusy(true);
    try { await onAnswer(request.id, allow); }
    finally { answering.current = false; setBusy(false); }
  }
  let parameters = request.arguments;
  try { parameters = JSON.stringify(JSON.parse(parameters), null, 2); } catch { /* 保留原始参数供核对。 */ }
  const Icon = approval.outcome === "ALLOWED_ONCE" ? ShieldCheck : ShieldQuestion;
  return (
    <section className={`approval-card ${waiting ? "waiting" : "settled"}`} aria-label={`${title}审批`}>
      <div className="approval-heading"><Icon size={15} /><strong>{waiting ? "确认操作" : label}</strong>
        <span>{title}</span></div>
      {waiting && <p>{request.reason}</p>}
      {target && <div className="approval-target">{target}</div>}
      <details className="approval-parameters"><summary>查看完整操作参数</summary><pre>{parameters}</pre></details>
      {waiting && <div className="approval-actions">
        <button type="button" disabled={!enabled || busy} onClick={() => void answer(false)}><X size={13} />拒绝</button>
        <button type="button" className="approval-allow" disabled={!enabled || busy} onClick={() => void answer(true)}>
          {busy ? <LoaderCircle size={13} className="tool-activity-spinner" /> : <Check size={13} />}允许本次
        </button>
      </div>}
    </section>
  );
}
