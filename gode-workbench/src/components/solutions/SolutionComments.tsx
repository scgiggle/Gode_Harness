import { useEffect, useRef, useState } from "react";
import { ChevronDown, ChevronUp, LoaderCircle, MessageSquare, RefreshCw, ThumbsUp } from "lucide-react";
import { useSolutionComments, type CommentOrder, type SolutionComment } from "../../lib/useSolutionComments";
import type { ProblemSolution } from "../../lib/useProblemSolutions";
import { SolutionAuthor } from "./SolutionAuthor";
import { SolutionContent } from "./SolutionContent";

type ArticleRef = Pick<ProblemSolution, "problemSlug" | "slug">;
type Feed = ReturnType<typeof useSolutionComments>;
const dateFormat = new Intl.DateTimeFormat("zh-CN", { year: "numeric", month: "2-digit", day: "2-digit", hour: "2-digit", minute: "2-digit", hour12: false });

function CommentFeedback({ feed, replies = false }: { feed: Feed; replies?: boolean }) {
  return <>
    {feed.loading && <div className="solution-comments-status" role="status" aria-label={replies ? "正在加载回复" : "正在加载评论"}><LoaderCircle size={16} className="submission-spinner" /></div>}
    {feed.error && <div className="solution-comments-status" role="alert"><span>{feed.error}</span>
      <button onClick={() => void feed.retry()} disabled={feed.loading}><RefreshCw size={12} />重试</button></div>}
    {!feed.loading && !feed.error && feed.page?.rows.length === 0 && <div className="solution-comments-status">{replies ? "暂无回复" : "暂无评论"}</div>}
    {!feed.loading && !feed.error && feed.page?.hasMore && <button className="solution-comments-more" onClick={() => void feed.load()}>
      <ChevronDown size={13} />{replies ? "加载更多回复" : "加载更多评论"}</button>}
  </>;
}
function CommentReplies({ article, commentId, originalUrl, preferredLanguage, active }: {
  article: ArticleRef; commentId: string; originalUrl: string; preferredLanguage: string; active: boolean;
}) {
  const feed = useSolutionComments(article.problemSlug, article.slug, "hot", commentId);
  const { load } = feed;
  useEffect(() => { void load(true); }, [load]);
  return <div className="solution-comment-replies" aria-label="评论回复">
    {feed.page?.rows.map(comment => <CommentItem key={comment.id} comment={comment} article={article} originalUrl={originalUrl} preferredLanguage={preferredLanguage} active={active} reply />)}
    <CommentFeedback feed={feed} replies />
  </div>;
}
function CommentItem({ comment, article, originalUrl, preferredLanguage, active, reply = false }: {
  comment: SolutionComment; article: ArticleRef; originalUrl: string; preferredLanguage: string; active: boolean; reply?: boolean;
}) {
  const [expanded, setExpanded] = useState(false), [opened, setOpened] = useState(false);
  const replyId = `solution-comment-replies-${comment.id}`;
  return <div className={`solution-comment${reply ? " is-reply" : ""}`} data-comment-id={comment.id}>
    <div className="solution-comment-heading"><SolutionAuthor author={comment.author} />
      {comment.pinned && <span className="solution-comment-pin">置顶</span>}
      {comment.createdAt && <time dateTime={comment.createdAt}>{dateFormat.format(new Date(comment.createdAt))}</time>}
    </div>
    <div className={`solution-comment-body${comment.hidden ? " is-hidden" : ""}`}>
      <SolutionContent content={comment.content} baseUrl={originalUrl} preferredLanguage={preferredLanguage} article={article} active={active} allowVideos={false} />
    </div>
    <div className="solution-comment-actions">
      <span aria-label={`${comment.likes} 人点赞`}><ThumbsUp size={12} />{comment.likes.toLocaleString("zh-CN")}</span>
      {comment.edited && <span>已编辑</span>}
      {!reply && comment.replyCount > 0 && <button aria-expanded={expanded} aria-controls={replyId} onClick={() => { setOpened(true); setExpanded(old => !old); }}>
        {expanded ? <ChevronUp size={12} /> : <MessageSquare size={12} />}{expanded ? "收起回复" : `${comment.replyCount.toLocaleString("zh-CN")} 条回复`}</button>}
    </div>
    {opened && <div id={replyId} hidden={!expanded}>
      <CommentReplies article={article} commentId={comment.id} originalUrl={originalUrl} preferredLanguage={preferredLanguage} active={active && expanded} />
    </div>}
  </div>;
}

export function SolutionComments({ article, originalUrl, preferredLanguage, active }: {
  article: ArticleRef; originalUrl: string; preferredLanguage: string; active: boolean;
}) {
  const section = useRef<HTMLElement>(null);
  const [requested, setRequested] = useState(false);
  const [order, setOrder] = useState<CommentOrder>("hot");
  const feed = useSolutionComments(article.problemSlug, article.slug, order);
  const { load } = feed;
  useEffect(() => {
    if (requested || !active || !section.current) return;
    const observer = new IntersectionObserver(entries => {
      if (entries.some(entry => entry.isIntersecting)) { setRequested(true); observer.disconnect(); }
    }, { root: section.current.closest(".solution-reader-scroll") });
    observer.observe(section.current);
    return () => observer.disconnect();
  }, [active, requested]);
  useEffect(() => { if (requested) void load(true); }, [requested, load]);
  return <section ref={section} className="solution-comments" aria-labelledby="solution-comments-title" aria-busy={feed.loading}>
    <header className="solution-comments-heading">
      <h2 id="solution-comments-title">评论{feed.page && <span title="主评论数，不含回复">{feed.page.total.toLocaleString("zh-CN")}</span>}</h2>
      <div className="solution-comments-sort" role="group" aria-label="评论排序">
        <button aria-pressed={order === "hot"} onClick={() => { setRequested(true); setOrder("hot"); }}>热门</button>
        <button aria-pressed={order === "newest"} onClick={() => { setRequested(true); setOrder("newest"); }}>最新</button>
      </div>
      <button className="icon-button" aria-label="刷新评论" data-tooltip="刷新评论" disabled={feed.loading} onClick={() => { if (!requested) setRequested(true); else void feed.load(true); }}><RefreshCw size={13} /></button>
    </header>
    {!requested && <button className="solution-comments-more" onClick={() => setRequested(true)}><MessageSquare size={13} />加载评论</button>}
    {feed.page?.rows.map(comment => <CommentItem key={`${order}:${comment.id}`} comment={comment} article={article} originalUrl={originalUrl} preferredLanguage={preferredLanguage} active={active} />)}
    <CommentFeedback feed={feed} />
  </section>;
}
