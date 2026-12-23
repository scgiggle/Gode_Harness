/** 从已提交用量汇总；null 表示接口没有报告，不能当成零。 */
export interface TokenUsageTotals {
  calls: number;
  reportedCalls: number;
  inputTokens: number;
  outputTokens: number;
  totalTokens: number;
  cacheReadTokens: number | null;
  cacheWriteTokens: number | null;
  reasoningTokens: number | null;
  cacheReportedCalls: number;
  legacyUntracked: boolean;
}

export interface TurnTokenUsage {
  turn: number;
  status: string;
  models: string[];
  totals: TokenUsageTotals;
}

export interface SessionTokenUsage extends TokenUsageTotals {
  latestTurn: TurnTokenUsage | null;
}
