export type Language = "java" | "python" | "javascript";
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
  contentHtml?: string;
  detailState?: "loading" | "ready" | "error" | "restricted";
  detailError?: string;
}

export const languageLabels: Record<Language, string> = {
  java: "Java",
  python: "Python",
  javascript: "JavaScript",
};
export const fileNames: Record<Language, string> = {
  java: "Solution.java",
  python: "solution.py",
  javascript: "solution.js",
};
export const difficultyClass = (difficulty: Difficulty) =>
  ({ 简单: "easy", 中等: "medium", 困难: "hard" })[difficulty];
