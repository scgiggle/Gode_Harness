/** 每条消息携带当前快照，是否向模型重复注入由后端按会话决定。 */
export interface ProblemContextPayload {
  problem: { slug: string; text: string } | null;
  includeCode: boolean;
  code: { language: string; text: string } | null;
}
