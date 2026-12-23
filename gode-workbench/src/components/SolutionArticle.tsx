import { useEffect, useRef, useState } from "react";
import { ExternalLink, LoaderCircle, RefreshCw } from "lucide-react";
import { solutionError, solutionTags, solutionUrl, type ProblemSolution, type SolutionDetail } from "../lib/useProblemSolutions";
import { SolutionContent } from "./solutions/SolutionContent";
import { SolutionAuthor } from "./solutions/SolutionAuthor";
import { SolutionComments } from "./solutions/SolutionComments";

export function SolutionArticle({ solution, preferredLanguage = "java", active = true }: { solution: ProblemSolution; preferredLanguage?: string; active?: boolean }) {
  const [detail, setDetail] = useState<SolutionDetail>();
  const [error, setError] = useState("");
  const [loading, setLoading] = useState(true);
  const [retry, setRetry] = useState(0);
  const scroll = useRef<HTMLDivElement>(null);
  const url = solutionUrl(solution);
  const tags = solutionTags(detail?.tags);
  useEffect(() => {
    let active = true;
    setLoading(true); setError(""); setDetail(undefined);
    scroll.current?.scrollTo(0, 0);
    const bridge = window.godeDesktop?.leetcodeSolutions;
    if (!bridge) {
      setLoading(false); setError("题解接口尚未加载，请完全退出并重启桌面应用。");
      return;
    }
    void bridge("detail", { problemSlug: solution.problemSlug, slug: solution.slug }).then(result => {
      if (!active) return;
      if (result.slug !== solution.slug || result.problemSlug !== solution.problemSlug) throw new Error("题解内容不匹配，请重新选择");
      setDetail(result);
    }).catch(cause => { if (active) setError(solutionError(cause)); })
      .finally(() => { if (active) setLoading(false); });
    return () => { active = false; };
  }, [solution.problemSlug, solution.slug, retry]);
  return <div className="solution-reader-scroll" ref={scroll}>
    <article className="solution-article">
      <header className="solution-article-heading">
        <div className="solution-article-kicker">题解 · {solution.author.slug === "leetcode-solution" ? "官方" : "社区"}</div>
        <h1>{detail?.title || solution.title}</h1>
        <div className="solution-article-meta"><SolutionAuthor author={(detail || solution).author} /><time>{solution.createdAt.slice(0, 10)}</time>
          <a href={url} target="_blank" rel="noreferrer">查看原文<ExternalLink size={12} /></a>
        </div>
      </header>
      {tags.length > 0 && <div className="solution-article-tags">{tags.map(tag => <span key={tag.slug || tag.name}>{tag.name}</span>)}</div>}
      {loading && <div className="solution-notice" role="status" aria-label="正在读取题解正文"><LoaderCircle size={18} className="submission-spinner" /></div>}
      {error && <div className="solution-notice" role="alert"><span>{error}</span><button className="submission-action" onClick={() => setRetry(old => old + 1)}><RefreshCw size={12} />重试</button></div>}
      {detail && <SolutionContent content={detail.content} baseUrl={url} preferredLanguage={preferredLanguage} article={solution} active={active} />}
      {detail && <SolutionComments article={solution} originalUrl={url} preferredLanguage={preferredLanguage} active={active} />}
    </article>
  </div>;
}
