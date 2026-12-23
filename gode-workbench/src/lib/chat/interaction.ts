export interface TodoItem {
  content: string;
  status: "pending" | "in_progress" | "completed";
}
export interface ApprovalView {
  request: { id: string; callId: string; toolName: string; arguments: string; reason: string };
  outcome: "ALLOWED_ONCE" | "REJECTED" | "CANCELLED" | "UNAVAILABLE" | null;
}

export interface UserQuestionItem {
  id: string;
  question: string;
  header: string;
  options: { label: string; description: string }[];
  multiSelect: boolean;
}
export interface UserQuestionAnswer {
  status: "ANSWERED" | "SKIPPED" | "CANCELLED" | "UNAVAILABLE";
  answers: { id: string; selected: string[]; custom: string }[];
}
export interface UserQuestionView {
  request: { id: string; callId: string; questions: UserQuestionItem[] };
  answer: UserQuestionAnswer | null;
}
