import { ArrowUpRight, Bookmark, Check, Circle, Lightbulb } from "lucide-react";
import { difficultyClass } from "../data/problems";
import type { Problem } from "../data/problems";
import type { LeetcodeProgress } from "../lib/useLeetcodeAccount";

export function ProblemDescription({
  problem,
  bookmarked,
  bookmarkBusy,
  bookmarkError,
  solved,
  officialStatus,
  onBookmark,
  onSolved,
  onHint,
  onRetry,
}: {
  problem: Problem;
  bookmarked: boolean;
  bookmarkBusy?: boolean;
  bookmarkError?: string;
  solved: boolean;
  officialStatus?: LeetcodeProgress;
  onBookmark: () => void;
  onSolved: () => void;
  onHint: () => void;
  onRetry: () => void;
}) {
  return (
    <section className="problem-description" aria-label="题目描述">
      <div className="problem-title-row">
        <div>
          <h1>
            <span>{problem.id}.</span> {problem.title}
            <a
              data-tooltip="在力扣打开题目"
              aria-label="在力扣打开题目"
              href={`https://leetcode.cn/problems/${problem.slug}/`}
              target="_blank"
              rel="noreferrer"
            >
              <ArrowUpRight size={17} />
            </a>
          </h1>
        </div>
        <div className="problem-actions">
          <button
            className={`icon-button ${bookmarked ? "bookmarked" : ""}`}
            data-tooltip={bookmarkBusy ? "正在同步收藏…" : bookmarkError || (bookmarked ? "取消收藏" : "收藏题目")}
            aria-label={bookmarked ? "取消收藏" : "收藏题目"}
            aria-pressed={bookmarked}
            disabled={bookmarkBusy}
            onClick={onBookmark}
          >
            <Bookmark size={17} fill={bookmarked ? "currentColor" : "none"} />
          </button>
          <button
            className={`solve-toggle ${solved ? "is-solved" : ""}`}
            onClick={onSolved}
          >
            {solved ? <Check size={13} /> : <Circle size={11} />}
            {solved ? "已掌握" : "标记完成"}
          </button>
        </div>
      </div>
      <div className="problem-meta">
        {officialStatus && (
          <span className={`official-progress ${officialStatus}`}>
            {officialStatus === "ac" ? "力扣已通过" : "力扣已尝试"}
          </span>
        )}
        <span
          className={`difficulty-badge ${difficultyClass(problem.difficulty)}`}
        >
          {problem.difficulty}
        </span>
        {problem.tags.map((tag) => (
          <span className="tag" key={tag}>
            {tag}
          </span>
        ))}
      </div>
      {problem.detailState === "loading" ? (
        <div className="catalog-detail-notice" role="status">
          正在加载题目…
        </div>
      ) : problem.detailState === "error" ? (
        <div className="catalog-detail-notice" role="alert">
          {problem.detailError}
          <button onClick={onRetry}>重试</button>
        </div>
      ) : problem.detailState === "restricted" ? (
        <div className="catalog-detail-notice">
          此题内容需要力扣账号权限，请在力扣打开。
        </div>
      ) : problem.contentHtml ? (
        <div
          className="leetcode-content"
          dangerouslySetInnerHTML={{ __html: problem.contentHtml }}
        />
      ) : (
        <>
          <div className="description-copy">
            {problem.description.map((text) => (
              <p key={text}>{text}</p>
            ))}
          </div>
          {problem.examples.map((example, index) => (
            <div className="example-box" key={index}>
              <span className="example-label">示例 {index + 1}</span>
              <div>
                <span>输入：</span>
                <code>{example.input}</code>
              </div>
              <div>
                <span>输出：</span>
                <code>{example.output}</code>
              </div>
              {example.explanation && <p>{example.explanation}</p>}
            </div>
          ))}
          <details className="constraints" open>
            <summary>
              约束 <span>{problem.constraints.length}</span>
            </summary>
            <ul>
              {problem.constraints.map((item) => (
                <li key={item}>{item}</li>
              ))}
            </ul>
          </details>
        </>
      )}
      <button className="inline-hint" onClick={onHint}>
        <Lightbulb size={13} />
        获取提示
        <ArrowUpRight size={13} />
      </button>
    </section>
  );
}
