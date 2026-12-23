import { useEffect, useRef, useState } from "react";
import { ArrowLeft, ArrowUpRight, BookOpenCheck, Check, Circle, List, Plus, RefreshCw, Search, Trash2 } from "lucide-react";
import type { Problem } from "../../data/problems";
import type { SubmissionState } from "../../lib/useLeetcodeSubmission";
import { readStored, writeStored } from "../../lib/storage";
import { useMistakeBook } from "../../lib/learning/useMistakeBook";
import { mistakeStatusLabel, type MistakeDraft, type MistakeReview } from "../../lib/learning/types";
import { MarkdownMessage } from "../MarkdownMessage";
import type { ReviewDraftRequest } from "../../lib/learning/types";

function Review({ review, latest }: { review: MistakeReview; latest: boolean }) {
  const draft = review.draft;
  return <details className="mistake-review" open={latest || undefined}>
    <summary>{latest ? "最新复盘" : "历史复盘"}<time>{new Date(review.createdAt).toLocaleString("zh-CN")}</time></summary>
    {([ ["错误概述", draft.errorSummary], ["失败原因", draft.failReason], ["失败用例", draft.failCase], ["分析", draft.analysis], ["复习计划", draft.actionPlan] ] as const)
      .filter(([, value]) => value).map(([label, value]) => <section key={label}><h4>{label}</h4><MarkdownMessage text={value} /></section>)}
    {draft.code && <details><summary>查看当时的代码 · {draft.language}</summary><pre>{draft.code}</pre></details>}
    {draft.submissionId && <a href={`https://leetcode.cn/submissions/detail/${encodeURIComponent(draft.submissionId)}/`} target="_blank" rel="noreferrer">力扣提交记录 <ArrowUpRight size={12} /></a>}
  </details>;
}
export function MistakeBookPanel({ owner, problem, code, language, submission, onOpenProblem, draftRequest, onDraftConsumed }: {
  owner: string; problem: Problem | null; code: string; language: string; submission?: SubmissionState;
  onOpenProblem: (slug: string) => void;
  draftRequest?: ReviewDraftRequest | null; onDraftConsumed?: () => void;
}) {
  const [keyword, setKeyword] = useState(""), [status, setStatus] = useState("");
  const [editing, setEditing] = useState<MistakeDraft>();
  const source = useRef({ content: "", id: "" });
  const autoSubmission = useRef("");
  const [draftError, setDraftError] = useState("");
  const [confirmDelete, setConfirmDelete] = useState(false);
  const book = useMistakeBook(owner, status, keyword);
  const entry = book.detail?.entry;
  useEffect(() => {
    if (!draftRequest || draftRequest.owner !== owner) return;
    setEditing(draftRequest.draft); setDraftError(""); source.current = { content: "", id: "" };
    autoSubmission.current = draftRequest.draft.submissionId;
    writeStored(`learning.mistake-draft.${owner}.${draftRequest.draft.problemSlug}`, draftRequest.draft);
    onDraftConsumed?.();
  }, [draftRequest, owner, onDraftConsumed]);
  function add() {
    if (!problem) return;
    const result = submission?.result;
    const draft: MistakeDraft = { problemSlug: problem.slug, problemId: String(problem.id), title: problem.title, difficulty: problem.difficulty,
      tags: problem.tags, errorSummary: result && !result.accepted ? result.status : "", failReason: result?.error ?? "",
      failCase: result && !result.accepted ? [result.input && "输入：" + result.input, result.output && "输出：" + result.output, result.expected && "预期：" + result.expected].filter(Boolean).join("\n") : "",
      analysis: "", actionPlan: "", code: submission?.submittedCode ?? code, language: submission?.language ?? language, submissionId: submission?.ticket?.submissionId ?? "" };
    const stored = readStored<MistakeDraft | null>(`learning.mistake-draft.${owner}.${problem.slug}`, null);
    const automatic = readStored<MistakeDraft | null>(`learning.auto-review.${owner}.${problem.slug}`, null);
    const selected = stored?.problemSlug === problem.slug ? stored : automatic?.problemSlug === problem.slug ? automatic : draft;
    autoSubmission.current = automatic?.submissionId === selected.submissionId && automatic?.code === selected.code ? selected.submissionId : "";
    setEditing(selected);
    source.current = readStored(`learning.mistake-source.${owner}.${problem.slug}`, { content: "", id: "" });
    setDraftError("");
  }
  function edit(field: keyof MistakeDraft, value: string) {
    if (!editing) return;
    const next = { ...editing, [field]: value }; setEditing(next);
    writeStored(`learning.mistake-draft.${owner}.${editing.problemSlug}`, next);
  }
  async function save() {
    if (!editing || !editing.errorSummary.trim()) return;
    const content = JSON.stringify(editing);
    // 自动草稿相同内容使用稳定保存编号，重复打开收录也不追加同一份复盘。
    const sourceId = source.current.content === content ? source.current.id : autoSubmission.current
      ? "submission:" + autoSubmission.current + ":" + [...new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(content)))].map(b => b.toString(16).padStart(2, "0")).join("")
      : "manual:" + crypto.randomUUID();
    // 请求前持久化编号；响应丢失、关闭页面后重试仍复用同一次复盘的幂等键。
    if (!writeStored(`learning.mistake-draft.${owner}.${editing.problemSlug}`, editing) ||
        !writeStored(`learning.mistake-source.${owner}.${editing.problemSlug}`, { content, id: sourceId })) {
      setDraftError("草稿或保存编号未能保存在本地，请检查磁盘后重试"); return;
    }
    setDraftError("");
    source.current = { content, id: sourceId };
    if (await book.command("save", { draft: editing, sourceId })) {
      writeStored(`learning.mistake-draft.${owner}.${editing.problemSlug}`, null); setEditing(undefined);
      writeStored(`learning.mistake-source.${owner}.${editing.problemSlug}`, { content: "", id: "" });
      const automatic = readStored<MistakeDraft | null>(`learning.auto-review.${owner}.${editing.problemSlug}`, null);
      if (automatic?.submissionId === autoSubmission.current) writeStored(`learning.auto-review.${owner}.${editing.problemSlug}`, null);
    }
  }
  return <section className="mistake-book" aria-label="错题本" aria-busy={book.loading || book.busy}>
    <header className="mistake-heading sidebar-panel-heading">
      <span className="sidebar-panel-title"><BookOpenCheck size={15} /><strong>错题本</strong></span>
      <div><button className="icon-button" aria-label="收录当前题目" data-tooltip="收录当前题目" disabled={book.busy || !problem} onClick={add}><Plus size={16} /></button>
        <button className="icon-button" aria-label="刷新错题本" data-tooltip="刷新错题本" disabled={book.loading || book.busy}
          onClick={() => entry ? void book.open(entry.id) : void book.load()}><RefreshCw size={14} className={book.loading ? "notes-spin" : ""} /></button></div>
    </header>
    {book.error && <div className="mistake-notice notes-error" role="alert">{book.error}</div>}
    {draftError && <div className="mistake-notice notes-error" role="alert">{draftError}</div>}
    {editing ? <div className="mistake-scroll mistake-editor">
      <button className="back-to-list" disabled={book.busy} onClick={() => setEditing(undefined)}><ArrowLeft size={14} />返回</button>
      <h3>{editing.problemId}. {editing.title}</h3>
      <p className="mistake-caption">保存到本机错题本，同题追加一条复盘。</p>
      {([ ["errorSummary", "错误概述", 3], ["failReason", "失败原因", 3], ["failCase", "失败用例", 4], ["analysis", "复盘分析", 5], ["actionPlan", "复习计划", 3] ] as const).map(([field, label, rows]) =>
        <label key={field}>{label}<textarea aria-label={label} rows={rows} value={editing[field]} onChange={event => edit(field, event.target.value)} /></label>)}
      <button className="notes-save" disabled={book.busy || !editing.errorSummary.trim()} onClick={() => void save()}>{book.busy ? "正在保存…" : "保存复盘"}</button>
    </div> : entry ? <div className="mistake-scroll">
      <button className="back-to-list" disabled={book.busy} onClick={() => { book.back(); setConfirmDelete(false); }}><ArrowLeft size={14} />错题列表</button>
      <h3 className="mistake-detail-title">{entry.problemId}. {entry.title}</h3>
      <div className="mistake-meta"><span className={`mistake-status ${entry.status}`}>{mistakeStatusLabel[entry.status]}</span><span>{entry.difficulty}</span><span>完成复习 {entry.reviewCount} 次</span></div>
      <div className="mistake-actions">
        <button disabled={book.busy} onClick={() => onOpenProblem(entry.problemSlug)}>打开题目</button>
        <button disabled={book.busy} onClick={() => void book.command("status", { id: entry.id, status: entry.status === "mastered" ? "pending" : "mastered" })}>
          {entry.status === "mastered" ? "标记为未掌握" : "标记为已掌握"}
        </button>
        <button className="icon-button" aria-label="删除错题" data-tooltip="删除错题" disabled={book.busy} onClick={() => setConfirmDelete(true)}><Trash2 size={14} /></button>
      </div>
      {confirmDelete && <div className="mistake-delete-confirm" role="group" aria-label="确认删除错题"><p>删除这道错题及全部复盘记录？</p><button disabled={book.busy} onClick={() => setConfirmDelete(false)}>取消</button>
        <button disabled={book.busy} onClick={async () => { if (await book.command("delete", { id: entry.id })) setConfirmDelete(false); }}>删除</button></div>}
      {book.detail?.reviews.map((review, index) => <Review key={review.id} review={review} latest={index === 0} />)}
      {book.detail?.hasMore && <button className="chat-history-more" disabled={book.loading} onClick={() => void book.open(entry.id, book.detail?.nextOffset)}>更早的复盘</button>}
    </div> : <>
      <label className="explorer-search mistake-search"><Search size={14} aria-hidden="true" /><input aria-label="搜索错题" placeholder="搜索题目、标签、易错点…" value={keyword} onChange={event => setKeyword(event.target.value)} /></label>
      <div className="explorer-filters mistake-filters" aria-label="错题状态筛选">
        {([["", List], ["pending", Circle], ["mastered", Check]] as const).map(([value, Icon]) => (
          <button key={value} className={status === value ? "filter-tab active" : "filter-tab"} aria-pressed={status === value} onClick={() => setStatus(value)}>
            <Icon size={12} aria-hidden="true" />
            {value ? mistakeStatusLabel[value] : "全部"}
          </button>
        ))}
      </div>
      <div className="mistake-scroll mistake-list">{book.page?.rows.map(row => <button key={row.id} className="mistake-list-item" onClick={() => { setConfirmDelete(false); void book.open(row.id); }}>
        <strong>{row.problemId}. {row.title}</strong><p>{row.errorSummary}</p><div className="mistake-meta"><span className={`mistake-status ${row.status}`}>{mistakeStatusLabel[row.status]}</span><span>{row.difficulty}</span></div>
      </button>)}
        {!book.loading && !book.error && !book.page?.rows.length && <p className="mistake-empty">{keyword || status ? "没有匹配的错题" : "还没有错题，可收录当前题目或让助手整理复盘。"}</p>}
        {book.page?.hasMore && <button className="chat-history-more" disabled={book.loading} onClick={() => void book.load(book.page?.nextOffset)}>加载更多</button>}
      </div>
    </>}
  </section>;
}
