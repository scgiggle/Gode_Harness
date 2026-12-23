import { Check, ExternalLink, Eye, LoaderCircle, RefreshCw } from "lucide-react";
import { solutionTags, useProblemSolutions, type ProblemSolution } from "../lib/useProblemSolutions";
import { SolutionAuthor } from "./solutions/SolutionAuthor";

function compactViews(views: number) {
  return views >= 10000 ? `${Number((views / 10000).toFixed(1))}万` : views.toLocaleString("zh-CN");
}

export function ProblemSolutions({ problemSlug, selectedSlug, onOpen }: {
  problemSlug: string;
  selectedSlug?: string;
  onOpen: (solution: ProblemSolution) => void;
}) {
  const { page, loading, error, load, retry } = useProblemSolutions(problemSlug);
  return <section className="solution-list" aria-label="当前题目的题解">
    <div className="solution-list-toolbar">
      <div className="solution-list-total"><strong>全部题解</strong>{page && <span>{page.total.toLocaleString("zh-CN")}</span>}</div>
      <a className="icon-button" href={`https://leetcode.cn/problems/${problemSlug}/solutions/`} target="_blank" rel="noreferrer" aria-label="在力扣查看题解" data-tooltip="在力扣查看"><ExternalLink size={13} /></a>
      <button className="icon-button" disabled={loading} onClick={() => void load(true)} aria-label="刷新题解" data-tooltip="刷新题解"><RefreshCw size={13} /></button>
    </div>
    <div className="solution-list-scroll">
      {page?.rows.map(row => <button key={row.slug}
        className={`solution-list-item${selectedSlug === row.slug ? " is-selected" : ""}`}
        aria-current={selectedSlug === row.slug ? "true" : undefined}
        aria-label={`阅读题解：${row.title}`} onClick={() => onOpen(row)}>
        <SolutionAuthor author={row.author} />
        <span className="solution-item-title"><strong>{row.title}</strong>{selectedSlug === row.slug && <Check size={13} aria-hidden="true" />}</span>
        {row.summary && <span className="solution-summary">{row.summary}</span>}
        {Boolean(row.tags?.length) && <span className="solution-item-tags">{solutionTags(row.tags).slice(0, 3).map(tag => <span key={tag.slug || tag.name}>{tag.name}</span>)}</span>}
        <span className="solution-list-meta">
          <time>{row.createdAt.slice(0, 10)}</time>
          {row.views !== null && <span title={`${row.views.toLocaleString("zh-CN")} 次浏览`}><Eye size={12} />{compactViews(row.views)}</span>}
        </span>
      </button>)}
      {error && <div className="solution-notice" role="alert"><span>{error}</span><button className="submission-action" disabled={loading} onClick={() => void retry()}>重试</button></div>}
      {loading ? <div className="solution-notice" role="status" aria-label="正在读取题解"><LoaderCircle size={16} className="submission-spinner" /></div>
        : !error && page && (page.hasMore ? <button className="solution-load-more" onClick={() => void load()}>加载更多</button>
          : !page.rows.length ? <div className="solution-notice">此题暂无公开题解。</div> : null)}
    </div>
  </section>;
}
