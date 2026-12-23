import { useCallback, useEffect, useRef, useState } from "react";
import { solutionError, type ProblemSolution } from "./useProblemSolutions";

export type CommentOrder = "hot" | "newest";
export interface SolutionComment {
  id: string;
  content: string;
  author: ProblemSolution["author"];
  createdAt: string;
  likes: number;
  replyCount: number;
  pinned: boolean;
  edited: boolean;
  hidden: boolean;
}
export interface SolutionCommentPage {
  problemSlug: string;
  slug: string;
  order: CommentOrder;
  commentId?: string;
  rows: SolutionComment[];
  total: number;
  nextOffset: number;
  hasMore: boolean;
}

/** 主评论与回复分别维护分页；切换题解、排序或卸载后丢弃旧结果。 */
export function useSolutionComments(problemSlug: string, slug: string, order: CommentOrder, commentId?: string) {
  const [page, setPage] = useState<SolutionCommentPage>();
  const [error, setError] = useState("");
  const [loading, setLoading] = useState(false);
  const current = useRef<SolutionCommentPage | undefined>(undefined);
  const busy = useRef(false), generation = useRef(0), lastReset = useRef(true);
  const load = useCallback(async (reset = false) => {
    if (busy.current) return;
    const bridge = window.godeDesktop?.leetcodeSolutions;
    if (!bridge) { setError("评论接口尚未加载，请完全退出并重启桌面应用。"); return; }
    const epoch = ++generation.current;
    busy.current = true; lastReset.current = reset;
    const previous = reset ? undefined : current.current;
    setLoading(true); setError("");
    try {
      const params = { problemSlug, slug, order, offset: previous?.nextOffset ?? 0 };
      const result = commentId
        ? await bridge("comment-replies", { ...params, commentId })
        : await bridge("comments", params);
      if (epoch !== generation.current) return;
      if (result.problemSlug !== problemSlug || result.slug !== slug || result.order !== order || result.commentId !== commentId)
        throw new Error("评论与当前题解不匹配，请刷新重试");
      const next = { ...result, rows: [...new Map([...(previous?.rows ?? []), ...result.rows].map(row => [row.id, row])).values()] };
      current.current = next; setPage(next);
    } catch (cause) {
      if (epoch === generation.current) setError(solutionError(cause));
    } finally {
      if (epoch === generation.current) { busy.current = false; setLoading(false); }
    }
  }, [problemSlug, slug, order, commentId]);
  useEffect(() => {
    current.current = undefined; busy.current = false;
    setPage(undefined); setError(""); setLoading(false);
    return () => { generation.current++; busy.current = false; };
  }, [load]);
  return { page, error, loading, load, retry: () => load(lastReset.current) };
}
