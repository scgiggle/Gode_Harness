import { useEffect, useLayoutEffect, useMemo, useRef, useState } from "react";
import {
  Check,
  BookOpen,
  ChevronDown,
  ChevronRight,
  ChevronsDownUp,
  CircleDot,
  Folder,
  FolderOpen,
  List,
  RefreshCw,
  Search,
  Star,
  X,
} from "lucide-react";
import { ProblemListRow } from "./ProblemListRow";
import type { ProblemId, ProblemSummary } from "../data/problems";
import type { CatalogStatus } from "../lib/catalog";
import type { LeetcodeProgress } from "../lib/useLeetcodeAccount";
import { Select } from "./Select";

type Row = { top: number; key: string } & (
  | { type: "folder"; category: string; count: number; open: boolean }
  | { type: "problem"; problem: ProblemSummary }
);
export type CatalogMode =
  "all" | "bookmarks" | "solved" | "accepted" | "attempted";
export function CatalogExplorer({
  selected,
  onSelect,
  bookmarks,
  solved,
  officialProgress,
  accountConnected,
  mode,
  onMode,
  problems,
  status,
  ready,
  error,
  onSync,
  syncing,
  syncLabel = "同步题库",
  active = true,
}: {
  selected: ProblemId | null;
  onSelect: (id: ProblemId) => void;
  bookmarks: ProblemId[];
  solved: ProblemId[];
  officialProgress: ReadonlyMap<string, LeetcodeProgress>;
  accountConnected: boolean;
  mode: CatalogMode;
  onMode: (mode: CatalogMode) => void;
  problems: ProblemSummary[];
  status: CatalogStatus | null;
  ready: boolean;
  error: string;
  onSync: () => void;
  syncing?: boolean;
  syncLabel?: string;
  active?: boolean;
}) {
  const [query, setQuery] = useState("");
  const [difficulty, setDifficulty] = useState("全部难度");
  const [expanded, setExpanded] = useState(new Set(["数组与哈希"]));
  const [viewport, setViewport] = useState({ top: 0, height: 600 });
  const tree = useRef<HTMLElement>(null);
  const categories = useMemo(
    () => [...new Set(problems.map((p) => p.category))],
    [problems],
  );
  const { rows, height, count } = useMemo(() => {
    const marked = new Set(mode === "bookmarks" ? bookmarks : solved);
    const search = query.trim().toLowerCase();
    const filtered = problems.filter(
      (p) =>
        `${p.id} ${p.title} ${p.english} ${p.tags.join(" ")}`
          .toLowerCase()
          .includes(search) &&
        (difficulty === "全部难度" || p.difficulty === difficulty) &&
        (mode === "all" ||
          (mode === "accepted"
            ? officialProgress.get(p.slug) === "ac"
            : mode === "attempted"
              ? officialProgress.get(p.slug) === "notac"
              : marked.has(p.id))),
    );
    const grouped = new Map<string, ProblemSummary[]>();
    for (const p of filtered) {
      const list = grouped.get(p.category) ?? [];
      list.push(p);
      grouped.set(p.category, list);
    }
    const rows: Row[] = [];
    let top = 0;
    for (const [category, items] of grouped) {
      const open = Boolean(search) || expanded.has(category);
      rows.push({
        type: "folder",
        key: `folder:${category}`,
        category,
        count: items.length,
        open,
        top,
      });
      top += 35;
      if (open)
        for (const problem of items) {
          rows.push({ type: "problem", key: problem.slug, problem, top });
          top += 36;
        }
      top += 6;
    }
    return { rows, height: top, count: filtered.length };
  }, [
    problems,
    query,
    difficulty,
    mode,
    bookmarks,
    solved,
    expanded,
    officialProgress,
  ]);
  useLayoutEffect(() => {
    const node = tree.current;
    if (!node || !active) return;
    const measure = () => {
      const height = node.clientHeight;
      // 隐藏的列表没有布局尺寸，不能用 0 覆盖有效的可见范围。
      if (height <= 0) return;
      const top = node.scrollTop;
      setViewport(old => old.height === height && old.top === top ? old : { top, height });
    };
    measure();
    const observer = new ResizeObserver(measure);
    observer.observe(node);
    return () => observer.disconnect();
  }, [active]);
  useEffect(() => {
    tree.current?.scrollTo({ top: 0 });
    setViewport((old) => ({ ...old, top: 0 }));
  }, [query, difficulty, mode, expanded, problems]);
  const visible = rows.filter(
    (row) =>
      row.top + 36 >= viewport.top - 180 &&
      row.top <= viewport.top + viewport.height + 180,
  );
  const running = syncing ?? status?.state === "running";
  const completed = problems.filter((p) =>
    accountConnected
      ? officialProgress.get(p.slug) === "ac"
      : solved.includes(p.id),
  ).length;
  return (
    <aside className="explorer">
      <div className="panel-heading sidebar-panel-heading">
        <span
          className="sidebar-panel-title"
          data-tooltip={`力扣题库，共 ${problems.length} 题${status?.updatedAt ? `，更新于 ${new Date(status.updatedAt).toLocaleString()}` : ""}`}
        >
          {mode === "bookmarks" ? <Star size={15} /> : <BookOpen size={15} />}
          <strong>{mode === "bookmarks" ? "收藏" : "题库"}</strong>
          <small className="catalog-count">{mode === "bookmarks" ? bookmarks.length : problems.length}</small>
        </span>
        <div className="catalog-actions">
          <button
            className="icon-button"
            data-tooltip={syncLabel}
            aria-label={syncLabel}
            disabled={running}
            onClick={onSync}
          >
            <RefreshCw size={14} className={running ? "sync-spinning" : ""} />
          </button>
          <button
            className="icon-button"
            data-tooltip="展开 / 折叠全部"
            aria-label="展开 / 折叠全部"
            onClick={() =>
              setExpanded((old) =>
                old.size === categories.length
                  ? new Set()
                  : new Set(categories),
              )
            }
          >
            <ChevronsDownUp size={15} />
          </button>
        </div>
      </div>
      <div className="explorer-search-row">
        <div className="explorer-search">
          <Search size={14} />
          <input
            aria-label="搜索题目"
            placeholder="搜索题目…"
            value={query}
            onChange={(e) => setQuery(e.target.value)}
          />
          {query && (
            <button
              className="icon-button"
              data-tooltip="清空搜索"
              aria-label="清空搜索"
              onClick={() => setQuery("")}
            >
              <X size={12} />
            </button>
          )}
        </div>
        <Select
          label="筛选难度"
          className="difficulty-select"
          value={difficulty}
          onChange={setDifficulty}
          options={[
            { value: "全部难度", label: "全部难度" },
            { value: "简单", label: "简单", tone: "easy" },
            { value: "中等", label: "中等", tone: "medium" },
            { value: "困难", label: "困难", tone: "hard" },
          ]}
        />
      </div>
      <div className="explorer-filters" aria-label="题目筛选">
        <button
          className={mode === "all" ? "filter-tab active" : "filter-tab"}
          onClick={() => onMode("all")}
        >
          <List size={12} />
          全部
        </button>
        <button
          className={mode === "bookmarks" ? "filter-tab active" : "filter-tab"}
          onClick={() => onMode("bookmarks")}
        >
          <Star size={12} />
          收藏
        </button>
        {accountConnected && (
          <>
            <button
              className={mode === "accepted" ? "filter-tab active" : "filter-tab"}
              onClick={() => onMode(mode === "accepted" ? "all" : "accepted")}
            >
              <Check size={12} />
              已通过
            </button>
            <button
              className={
                mode === "attempted" ? "filter-tab active" : "filter-tab"
              }
              onClick={() => onMode(mode === "attempted" ? "all" : "attempted")}
            >
              <CircleDot size={12} />
              已尝试
            </button>
          </>
        )}
      </div>
      <nav
        className="problem-tree"
        aria-label="题目列表"
        ref={tree}
        tabIndex={0}
        onScroll={(e) => {
          const { scrollTop: top, clientHeight: height } = e.currentTarget;
          if (height > 0) setViewport(old => old.top === top && old.height === height ? old : { top, height });
        }}
      >
        <div className="catalog-virtual-list" style={{ height }}>
          {visible.map((row) => (
            <div
              className="catalog-virtual-row"
              style={{ top: row.top }}
              key={row.key}
            >
              {row.type === "folder" ? (
                <button
                  className="folder-row"
                  aria-expanded={row.open}
                  onClick={() =>
                    setExpanded((old) => {
                      const next = new Set(old);
                      if (next.has(row.category)) next.delete(row.category);
                      else next.add(row.category);
                      return next;
                    })
                  }
                >
                  {row.open ? (
                    <ChevronDown size={13} />
                  ) : (
                    <ChevronRight size={13} />
                  )}
                  {row.open ? <FolderOpen size={15} /> : <Folder size={15} />}
                  <span>{row.category}</span>
                  <small>{row.count}</small>
                </button>
              ) : (
                <ProblemListRow
                  problem={row.problem}
                  selected={selected === row.problem.id}
                  state={{
                    officialStatus: officialProgress.get(row.problem.slug),
                    solved: solved.includes(row.problem.id),
                    bookmarked: bookmarks.includes(row.problem.id),
                    paidOnly: row.problem.paidOnly,
                  }}
                  onSelect={() => onSelect(row.problem.id)}
                />
              )}
            </div>
          ))}
        </div>
        {!count && (
          <div className="empty-search">
            <Search size={23} />
            <p>{problems.length ? "没有找到题目" : "暂无题目"}</p>
          </div>
        )}
      </nav>
      <div className="explorer-bottom">
        {running ? (
          <div className="catalog-status" role="status">
            {syncing !== undefined ? "正在同步力扣收藏…" : <>同步中 {status?.fetched ?? 0} / {status?.total || "…"}</>}
          </div>
        ) : error ? (
          <button
            className="catalog-status catalog-error"
            onClick={onSync}
            data-tooltip={`${error}，点击重试`}
          >
            {ready ? "同步失败，点击重试" : error}
          </button>
        ) : !ready ? (
          <div className="catalog-status">等待题库连接</div>
        ) : null}
        <div className="daily-caption">
          <span>{accountConnected ? "力扣已通过" : "已掌握"}</span>
          <span>
            <strong>{completed}</strong> / {problems.length}
          </span>
        </div>
        <div className="progress-track">
          <div
            style={{
              width: `${problems.length ? (completed / problems.length) * 100 : 0}%`,
            }}
          />
        </div>
      </div>
    </aside>
  );
}
