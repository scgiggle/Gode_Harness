/** 使用力扣的原始 langSlug；Python 和 Python3 是不同语言。 */
export type Language = string;
export type Difficulty = "简单" | "中等" | "困难";
export type ProblemId = number | string;
export interface ProblemSummary {
  id: ProblemId;
  title: string;
  english: string;
  slug: string;
  difficulty: Difficulty;
  category: string;
  tags: string[];
  paidOnly?: boolean;
}
export interface Problem extends ProblemSummary {
  description: string[];
  examples: { input: string; output: string; explanation?: string }[];
  constraints: string[];
  hint: string;
  templates: Record<Language, string>;
  languages: { slug: Language; name: string }[];
  contentHtml?: string;
  detailState?: "loading" | "ready" | "error" | "restricted";
  detailError?: string;
}

export const difficultyClass = (difficulty: Difficulty) =>
  ({ 简单: "easy", 中等: "medium", 困难: "hard" })[difficulty];
