import { useCallback, useEffect, useRef, useState } from "react";
import type { Problem, ProblemId, ProblemSummary } from "../data/problems";
import {
  catalogRequest,
  loadCatalog,
  loadProblem,
  pendingProblem,
} from "./catalog";
import type { CatalogStatus } from "./catalog";

export function useProblemCatalog(selected: ProblemId | null) {
  const [problems, setProblems] = useState<ProblemSummary[]>([]);
  const [ready, setReady] = useState(false);
  const [status, setStatus] = useState<CatalogStatus | null>(null);
  const [error, setError] = useState("");
  const [reload, setReload] = useState(0);
  const [detailReload, setDetailReload] = useState(0);
  const [activeDetail, setActiveDetail] = useState<Problem | null>(null);
  const details = useRef(new Map<string, Problem>());
  const version = useRef("");

  useEffect(() => {
    let cancelled = false;
    let timer: ReturnType<typeof setTimeout>;
    let startupFailures = 0,
      startedSync = false;
    async function poll() {
      try {
        let next = await catalogRequest<CatalogStatus>("status");
        if (cancelled) return;
        if (next.service !== "gode-catalog")
          throw new Error("题库服务地址不正确");
        if (!next.saved) {
          setProblems(previous => previous.length ? [] : previous);
          setReady(false);
          version.current = "";
          details.current.clear();
        } else if (next.updatedAt && next.updatedAt !== version.current) {
          const loaded = await loadCatalog();
          if (cancelled) return;
          version.current = loaded.updatedAt;
          setProblems(loaded.problems);
          setReady(true);
        }
        if (!next.saved && next.state === "idle" && !startedSync) {
          startedSync = true;
          next = await catalogRequest<CatalogStatus>("sync");
          if (cancelled) return;
        }
        setStatus(next);
        setError(next.error || "");
        startupFailures = 0;
        if (
          next.state === "running" ||
          (next.saved && next.updatedAt !== version.current)
        )
          timer = setTimeout(poll, 1500);
      } catch {
        if (cancelled) return;
        startupFailures++;
        setError(
          startupFailures < 45
            ? "题库服务连接中…"
            : "题库服务未连接，请启动后重试",
        );
        if (startupFailures < 45) timer = setTimeout(poll, 1500);
      }
    }
    void poll();
    return () => {
      cancelled = true;
      clearTimeout(timer);
    };
  }, [reload]);

  const sync = useCallback(async () => {
    try {
      const next = await catalogRequest<CatalogStatus>("sync");
      setStatus(next);
      setError("");
      setReload((n) => n + 1);
    } catch {
      setError("题库服务未连接，请启动后重试");
      setReload((n) => n + 1);
    }
  }, []);
  const item = problems.find((p) => p.id === selected) ?? problems[0] ?? null;
  useEffect(() => {
    if (!ready || !item) {
      setActiveDetail(null);
      return;
    }
    let cancelled = false;
    const cached = details.current.get(item.slug);
    if (cached) {
      setActiveDetail(cached);
      return;
    }
    setActiveDetail(null);
    loadProblem(item)
      .then((value) => {
        details.current.set(item.slug, value);
        if (!cancelled) setActiveDetail(value);
      })
      .catch(() => {
        if (!cancelled)
          setActiveDetail({
            ...pendingProblem(item),
            detailState: "error",
            detailError: "详情加载失败，请检查网络后重试。",
          });
      });
    return () => {
      cancelled = true;
    };
  }, [ready, item, detailReload]);
  const problem = item
    ? ((activeDetail?.slug === item.slug
        ? activeDetail
        : details.current.get(item.slug)) ?? pendingProblem(item))
    : null;
  return {
    problems,
    problem,
    ready,
    status,
    error,
    sync,
    retryDetail: () => {
      if (item) details.current.delete(item.slug);
      setDetailReload((n) => n + 1);
    },
  };
}
