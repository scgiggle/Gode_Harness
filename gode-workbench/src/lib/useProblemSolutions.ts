import { useCallback, useEffect, useRef, useState } from "react";

export interface ProblemSolution {
  problemSlug: string;
  slug: string;
  title: string;
  summary: string;
  author: { name: string; slug: string; avatar?: string };
  createdAt: string;
  views: number | null;
  tags?: { slug: string; name: string }[];
}
export interface SolutionPage {
  problemSlug: string;
  rows: ProblemSolution[];
  total: number;
  nextOffset: number;
  hasMore: boolean;
}
export interface SolutionDetail extends ProblemSolution { content: string; topicId: number | null; commentCount: number | null }
export interface SolutionVideoInfo {
  problemSlug: string;
  slug: string;
  uuid: string;
  videoId: string;
  playAuth: string;
  coverUrl: string;
  width: number;
  height: number;
}
export function solutionTags(tags: ProblemSolution["tags"]) {
  const seen = new Set<string>();
  return (tags ?? []).filter(tag => {
    const label = tag.name.toLowerCase().replace(/\s+/g, "");
    const key = ({ cpp: "c++", python3: "python", golang: "go" } as Record<string, string>)[label] ?? label;
    if (seen.has(key)) return false;
    seen.add(key); return true;
  });
}
export const solutionUrl = (row: ProblemSolution) =>
  `https://leetcode.cn/problems/${row.problemSlug}/solution/${row.slug}/`;
export function solutionError(error: unknown) {
  const message = error instanceof Error ? error.message.replace(/^Error invoking remote method '[^']+': (Error: )?/, "") : "题解读取失败，请重试";
  return /No handler registered|leetcodeSolutions is not a function/.test(message)
    ? "题解接口尚未加载，请完全退出并重启桌面应用。" : message;
}

/** 每次挂载对应一题、一个账号；离开后丢弃迟到的请求结果。 */
export function useProblemSolutions(problemSlug: string) {
  const [page, setPage] = useState<SolutionPage>();
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState("");
  const current = useRef<SolutionPage | undefined>(undefined);
  const busy = useRef(false), generation = useRef(0);
  const lastReset = useRef(true);
  const load = useCallback(async (reset = false) => {
    if (busy.current) return;
    const bridge = window.godeDesktop?.leetcodeSolutions;
    if (!bridge) { setError("请在重启后的桌面应用中查看题解。"); return; }
    busy.current = true;
    lastReset.current = reset;
    const epoch = ++generation.current;
    const previous = reset ? undefined : current.current;
    setLoading(true); setError("");
    try {
      const result = await bridge("list", { problemSlug, offset: previous?.nextOffset ?? 0 });
      if (epoch !== generation.current) return;
      if (result.problemSlug !== problemSlug) throw new Error("题解与当前题目不匹配，请刷新重试");
      const next = { ...result, rows: [...new Map([...(previous?.rows ?? []), ...result.rows].map(row => [row.slug, row])).values()] };
      current.current = next;
      setPage(next);
    } catch (cause) {
      if (epoch === generation.current) setError(solutionError(cause));
    } finally {
      if (epoch === generation.current) { busy.current = false; setLoading(false); }
    }
  }, [problemSlug]);
  useEffect(() => {
    busy.current = false;
    current.current = undefined;
    setPage(undefined);
    void load(true);
    return () => { generation.current++; busy.current = false; };
  }, [load]);
  return { page, loading, error, load, retry: () => load(lastReset.current) };
}
