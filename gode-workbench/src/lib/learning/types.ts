export type MistakeStatus = "pending" | "mastered";
export const mistakeStatusLabel: Record<MistakeStatus, string> = { pending: "未掌握", mastered: "已掌握" };
export interface MistakeDraft {
  problemSlug: string; problemId: string; title: string; difficulty: string; tags: string[];
  errorSummary: string; failReason: string; failCase: string; analysis: string; actionPlan: string;
  code: string; language: string; submissionId: string;
}
export interface MistakeEntry {
  id: string; owner: string; problemSlug: string; problemId: string; title: string; difficulty: string;
  tags: string[]; errorSummary: string; status: MistakeStatus; reviewCount: number;
  nextReviewAt: string | null; createdAt: string; updatedAt: string;
}
export interface MistakeReview { id: string; mistakeId: string; sourceId: string; sourceSessionId: string; createdAt: string; draft: MistakeDraft }
export interface MistakePage { rows: MistakeEntry[]; total: number; nextOffset: number; hasMore: boolean }
export interface MistakeDetail { entry: MistakeEntry; reviews: MistakeReview[]; total: number; nextOffset: number; hasMore: boolean }
export interface MistakeParams {
  owner: string; id?: string; offset?: number; status?: string; keyword?: string; draft?: MistakeDraft;
  sourceId?: string; sourceSessionId?: string;
}
export interface LearningChanged { kind: "notes" | "mistakes" | "memories"; owner: string; problemSlug?: string }
export interface LearningMemory { id: string; type: "preference" | "knowledge_gap" | "common_mistake"; content: string; sessionId: string; updatedAt: string }
export interface PracticeRecommendations {
  problems: { slug: string; id: string; title: string; difficulty: string }[];
  source: "leetcode-similar";
}
export interface ReviewDraftRequest { id: string; owner: string; draft: MistakeDraft }
