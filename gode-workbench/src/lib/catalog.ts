import DOMPurify from "dompurify";
import type { Difficulty, Problem, ProblemSummary } from "../data/problems";
import { availableLanguages } from "./languages";

export interface CatalogStatus {
  service: string;
  state: "idle" | "running" | "failed";
  fetched: number;
  total: number;
  saved: number;
  updatedAt: string | null;
  error: string | null;
}
interface CatalogEntry {
  id: string;
  slug: string;
  title: string;
  english: string;
  difficulty: Difficulty;
  paidOnly: boolean;
  tags: { slug: string; name: string }[];
}
interface CatalogDetail {
  slug: string;
  contentHtml: string;
  templates: Record<string, string>;
  languages?: { slug: string; name: string }[];
  sampleTestCase: string;
  hints: string[];
  available: boolean;
}
export async function catalogRequest<T>(
  action: "status" | "sync" | "problems" | "detail",
  params?: { skip?: number; slug?: string },
): Promise<T> {
  if (window.godeDesktop?.catalog)
    return (await window.godeDesktop.catalog(action, params)) as T;
  const query = new URLSearchParams();
  if (params?.skip !== undefined) query.set("skip", String(params.skip));
  if (params?.slug) query.set("slug", params.slug);
  const response = await fetch(`/api/catalog/${action}?${query}`, {
    method: action === "sync" ? "POST" : "GET",
    signal: AbortSignal.timeout(action === "detail" ? 90000 : 10000),
  });
  const body = await response.json();
  if (!response.ok) throw new Error(body.error || "题库请求失败");
  return body as T;
}

// One primary folder per question; all original tags remain searchable.
const groups: [string, string[]][] = [
  ["数据库", ["database"]],
  ["Shell", ["shell"]],
  ["链表", ["linked-list"]],
  ["二叉树与树", ["binary-tree", "binary-search-tree", "tree"]],
  [
    "图与搜索",
    ["graph", "breadth-first-search", "depth-first-search", "union-find"],
  ],
  ["动态规划", ["dynamic-programming", "memoization"]],
  ["回溯", ["backtracking"]],
  ["双指针与滑动窗口", ["two-pointers", "sliding-window"]],
  ["二分查找", ["binary-search"]],
  ["栈与队列", ["stack", "queue", "monotonic-stack", "monotonic-queue"]],
  ["堆与优先队列", ["heap-priority-queue"]],
  ["贪心", ["greedy"]],
  ["字符串", ["string", "trie", "string-matching"]],
  ["数组与哈希", ["array", "hash-table", "matrix"]],
  ["数学与位运算", ["math", "bit-manipulation", "number-theory", "geometry"]],
];
function summary(entry: CatalogEntry): ProblemSummary {
  const slugs = new Set(entry.tags.map((tag) => tag.slug));
  return {
    ...entry,
    id: /^\d+$/.test(entry.id) ? Number(entry.id) : entry.id,
    category:
      groups.find(([, tags]) => tags.some((tag) => slugs.has(tag)))?.[0] ??
      "其他题目",
    tags: entry.tags.map((tag) => tag.name),
  };
}
export async function loadCatalog(): Promise<{
  problems: ProblemSummary[];
  updatedAt: string;
}> {
  const all: CatalogEntry[] = [];
  let total = -1,
    updatedAt = "";
  do {
    const page = await catalogRequest<{
      total: number;
      updatedAt: string;
      problems: CatalogEntry[];
    }>("problems", { skip: all.length });
    if (total < 0) {
      total = page.total;
      updatedAt = page.updatedAt;
    }
    if (
      page.total !== total ||
      page.updatedAt !== updatedAt ||
      total > 30000 ||
      (all.length < total && !page.problems.length)
    )
      throw new Error("题库正在更新，请重新加载");
    all.push(...page.problems);
  } while (all.length < total);
  if (all.length !== total || new Set(all.map((p) => p.slug)).size !== total)
    throw new Error("题库目录不完整，请重新加载");
  return { problems: all.map(summary), updatedAt };
}
export function pendingProblem(item: ProblemSummary): Problem {
  return {
    ...item,
    description: [],
    examples: [],
    constraints: [],
    hint: "可在右侧对话中询问这道题的解题思路。",
    templates: {},
    languages: [],
    detailState: "loading",
  };
}
export async function loadProblem(item: ProblemSummary): Promise<Problem> {
  const detail = await catalogRequest<CatalogDetail>("detail", {
    slug: item.slug,
  });
  if (detail.slug !== item.slug) throw new Error("返回的题目不匹配");
  const sanitizedHtml = DOMPurify.sanitize(detail.contentHtml, {
    ALLOWED_TAGS: [
      "p",
      "br",
      "pre",
      "code",
      "strong",
      "b",
      "em",
      "i",
      "u",
      "ul",
      "ol",
      "li",
      "sup",
      "sub",
      "img",
      "a",
      "table",
      "thead",
      "tbody",
      "tr",
      "th",
      "td",
      "blockquote",
      "span",
      "div",
      "hr",
    ],
    ALLOWED_ATTR: [
      "href",
      "src",
      "alt",
      "width",
      "height",
      "title",
      "colspan",
      "rowspan",
    ],
    FORBID_ATTR: ["title"],
  });
  const doc = new DOMParser().parseFromString(sanitizedHtml, "text/html");
  for (const paragraph of doc.querySelectorAll("p")) {
    if (!paragraph.textContent?.trim() && !paragraph.querySelector("img"))
      paragraph.remove();
  }
  const contentHtml = doc.body.innerHTML;
  const examples: Problem["examples"] = [];
  for (const pre of doc.querySelectorAll("pre")) {
    const match = pre.textContent?.match(
      /(?:输入|Input)\s*[:：]\s*([\s\S]*?)(?:输出|Output)\s*[:：]\s*([\s\S]*?)(?:(?:解释|说明|Explanation)\s*[:：]\s*([\s\S]*))?$/i,
    );
    if (match)
      examples.push({
        input: match[1].trim(),
        output: match[2].trim(),
        explanation: match[3]?.trim(),
      });
  }
  const hint = detail.hints[0]
    ? new DOMParser().parseFromString(
        DOMPurify.sanitize(detail.hints[0]),
        "text/html",
      ).body.textContent || ""
    : "可在右侧对话中询问这道题的解题思路。";
  const languages = availableLanguages(detail.templates, detail.languages);
  return {
    ...pendingProblem(item),
    contentHtml,
    examples,
    hint,
    detailState: detail.available ? "ready" : "restricted",
    templates: Object.fromEntries(languages.map(({ value }) => [value, detail.templates[value]])),
    languages: languages.map(({ value, label }) => ({ slug: value, name: label })),
  };
}
