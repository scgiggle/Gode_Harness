import { useCallback, useEffect, useRef, useState } from "react";
import { Brain, Compass, RefreshCw, Trash2 } from "lucide-react";
import type { Problem } from "../../data/problems";
import type { LearningMemory, PracticeRecommendations } from "../../lib/learning/types";
import { learningError } from "../../lib/learning/useMistakeBook";
import { ProblemListRow, type ProblemRowState } from "../ProblemListRow";

/** 从活动栏打开的独立学习面板；仅打开时加载，所有操作固定到当前账号。 */
export function LearningSidebarPanel({ owner, view, problem, onOpenProblem, getProblemState }: {
  owner: string; view: "recommend" | "memories"; problem: Problem | null; onOpenProblem: (slug: string) => void;
  getProblemState?: (slug: string) => ProblemRowState;
}) {
  const problemSlug = view === "recommend" ? problem?.slug : undefined;
  const title = view === "recommend" ? "官方相似题" : "学习记忆";
  const Icon = view === "recommend" ? Compass : Brain;
  const [recommendations, setRecommendations] = useState<PracticeRecommendations>();
  const [memories, setMemories] = useState<LearningMemory[]>([]);
  const [loading, setLoading] = useState(false), [error, setError] = useState("");
  const [confirmClear, setConfirmClear] = useState(false);
  const epoch = useRef(0);
  const mounted = useRef(false), mutating = useRef(false), refreshQueued = useRef(false);
  const load = useCallback(async (silent = false) => {
    const version = ++epoch.current; if (!silent) setLoading(true); setError("");
    if (view === "recommend" && !problemSlug) { setLoading(false); return; }
    try {
      const bridge = window.godeDesktop?.learningCoach;
      if (!bridge) throw new Error("请重启桌面应用以启用学习功能");
      if (view === "recommend") {
        if (!problemSlug) return;
        const response = await bridge("recommend", { owner, problemSlug });
        if (version === epoch.current) setRecommendations(response);
      } else {
        const response = await bridge("memories", { owner });
        if (version === epoch.current) setMemories(response.memories);
      }
    } catch (cause) { if (version === epoch.current) setError(learningError(cause)); }
    finally { if (version === epoch.current) setLoading(false); }
  }, [owner, problemSlug, view]);
  useEffect(() => {
    mounted.current = true; setRecommendations(undefined); setMemories([]); setConfirmClear(false); void load();
    return () => { mounted.current = false; refreshQueued.current = false; epoch.current++; };
  }, [load]);
  useEffect(() => {
    if (view !== "memories") return;
    return window.godeDesktop?.onLearningChanged(event => {
      if (event.kind !== "memories" || event.owner !== owner) return;
      if (mutating.current) { refreshQueued.current = true; return; }
      void load(true);
    });
  }, [view, owner, load]);
  async function remove(id?: string) {
    if (loading || mutating.current) return;
    mutating.current = true;
    const version = ++epoch.current; setLoading(true); setError("");
    try {
      await window.godeDesktop!.learningCoach(id ? "forget" : "clear-memory", { owner, id });
      if (version !== epoch.current) return;
      setConfirmClear(false); refreshQueued.current = false; await load();
    } catch (cause) { if (version === epoch.current) setError(learningError(cause)); }
    finally {
      mutating.current = false;
      if (version === epoch.current) setLoading(false);
      if (mounted.current && refreshQueued.current) { refreshQueued.current = false; void load(true); }
    }
  }
  return <section className="learning-sidebar-panel" aria-label={title} aria-busy={loading}>
    <header className="panel-heading sidebar-panel-heading">
      <span className="sidebar-panel-title"><Icon size={15} /><strong>{title}</strong></span>
      <div className="learning-sidebar-actions">
        {view === "memories" && memories.length > 0 && <button className="icon-button" aria-label="清空学习记忆" data-tooltip="清空学习记忆" disabled={loading} onClick={() => setConfirmClear(true)}><Trash2 size={14} /></button>}
        <button className="icon-button" aria-label={`刷新${title}`} data-tooltip="刷新" disabled={loading || (view === "recommend" && !problemSlug)} onClick={() => void load()}><RefreshCw size={14} className={loading ? "notes-spin" : ""} /></button>
      </div>
    </header>
    <div className="learning-sidebar-body">
      {view === "recommend" && problem && <p className="learning-panel-context" title={`${problem.id}. ${problem.title}`}>{problem.id}. {problem.title}</p>}
      {loading && <p className="learning-caption">正在加载…</p>}
      {view === "recommend" && !problemSlug && <p className="learning-caption">请先选择题目</p>}
      {error && <p className="notes-error" role="alert">{error}<button disabled={loading} onClick={() => void load()}>重试</button></p>}
      {!loading && !error && view === "recommend" && recommendations && <>
        <div className="practice-recommendations" role="group" aria-label="力扣相似题">
          {recommendations.problems.map(p => <ProblemListRow key={p.slug} problem={p}
            state={getProblemState?.(p.slug)} selected={p.slug === problemSlug}
            onSelect={() => onOpenProblem(p.slug)} />)}
        </div>
        {!recommendations.problems.length && <p className="learning-caption">力扣暂未提供这道题的相似题。</p>}
      </>}
      {!loading && view === "memories" && <>
        {confirmClear && <div className="mistake-delete-confirm">清空当前账号的全部学习记忆？<button onClick={() => setConfirmClear(false)}>取消</button><button onClick={() => void remove()}>确认清空</button></div>}
        {memories.map(m => <div className="learning-memory-row" key={m.id}><div><small>{({ preference: "学习偏好", knowledge_gap: "自述薄弱点", common_mistake: "常见错误" })[m.type]}</small><p>{m.content}</p></div>
          <button className="icon-button" disabled={loading} aria-label={`删除记忆：${m.content}`} onClick={() => void remove(m.id)}><Trash2 size={13} /></button></div>)}
        {!memories.length && !error && <p className="learning-caption">暂无记忆。可以告诉助手：“以后请用提示引导我”或“我不熟悉动态规划”。</p>}
        <p className="learning-caption">保存在本机，跨会话使用。</p>
      </>}
    </div>
  </section>;
}
