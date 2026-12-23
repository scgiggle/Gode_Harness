import { useRef, useState } from "react";
import { Check, CircleHelp, LoaderCircle } from "lucide-react";
import type { UserQuestionView, UserQuestionAnswer } from "../../lib/chat/interaction";

/** 只收集明确提交的回答，不自动选择推荐选项。 */
export function UserQuestionCard({ question, enabled, onAnswer }: {
  question: UserQuestionView;
  enabled: boolean;
  onAnswer: (id: string, answer: UserQuestionAnswer) => Promise<boolean>;
}) {
  const [selected, setSelected] = useState<Record<string, string[]>>({});
  const [custom, setCustom] = useState<Record<string, string>>({});
  const [busy, setBusy] = useState(false);
  const answering = useRef(false);
  const waiting = question.answer === null;
  const valid = question.request.questions.every(item => (selected[item.id]?.length ?? 0) > 0 || custom[item.id]?.trim());
  const status = question.answer?.status;
  async function submit(skip: boolean) {
    if (!enabled || !waiting || answering.current || (!skip && !valid)) return;
    answering.current = true; setBusy(true);
    try {
      await onAnswer(question.request.id, skip ? { status: "SKIPPED", answers: [] } : {
        status: "ANSWERED",
        answers: question.request.questions.map(item => ({ id: item.id, selected: selected[item.id] ?? [], custom: custom[item.id]?.trim() ?? "" })),
      });
    } finally { answering.current = false; setBusy(false); }
  }
  return <section className={`user-question-card ${waiting ? "waiting" : "settled"}`} aria-label="Gode 提问">
    <div className="user-question-heading"><CircleHelp size={15} /><strong>{waiting ? "需要你的选择" : status === "ANSWERED" ? "已回答" : status === "SKIPPED" ? "已跳过" : "提问已结束"}</strong></div>
    {question.request.questions.map(item => {
      const saved = question.answer?.answers.find(answer => answer.id === item.id);
      return <fieldset key={item.id} disabled={!enabled || busy || !waiting}>
        <legend>{item.header && <small>{item.header}</small>}{item.question}</legend>
        {waiting ? <>
          {item.options.length > 0 && <div className="user-question-options">{item.options.map(option => {
            const checked = selected[item.id]?.includes(option.label) ?? false;
            return <label key={option.label} className={checked ? "selected" : ""}>
              <input type={item.multiSelect ? "checkbox" : "radio"} name={`${question.request.id}-${item.id}`}
                checked={checked} onChange={() => setSelected(old => ({ ...old, [item.id]: item.multiSelect
                  ? checked ? (old[item.id] ?? []).filter(label => label !== option.label) : [...(old[item.id] ?? []), option.label]
                  : [option.label] }))} />
              <span><strong>{option.label}</strong>{option.description && <small>{option.description}</small>}</span>
            </label>;
          })}</div>}
          <textarea aria-label={`${item.question} 自定义回答`} placeholder={item.options.length ? "或填写自己的想法…" : "填写回答…"}
            rows={2} maxLength={4000} value={custom[item.id] ?? ""} onChange={event => setCustom(old => ({ ...old, [item.id]: event.target.value }))} />
        </> : saved && <p className="user-question-saved">{[...saved.selected, saved.custom].filter(Boolean).join("；")}</p>}
      </fieldset>;
    })}
    {waiting && <div className="user-question-actions">
      <button type="button" disabled={!enabled || busy} onClick={() => void submit(true)}>跳过</button>
      <button type="button" className="user-question-submit" disabled={!enabled || busy || !valid} onClick={() => void submit(false)}>
        {busy ? <LoaderCircle size={13} className="tool-activity-spinner" /> : <Check size={13} />}提交回答
      </button>
    </div>}
  </section>;
}
