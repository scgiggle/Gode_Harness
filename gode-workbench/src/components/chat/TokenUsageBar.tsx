import { ChevronRight, Info } from "lucide-react";
import type { SessionTokenUsage, TokenUsageTotals } from "../../lib/chat/tokenUsage";

/** 折叠显示总量，展开显示会话和最近一轮的输入、输出、缓存命中。 */
export function TokenUsageBar({ usage, pending }: { usage: SessionTokenUsage | null; pending: boolean }) {
  const metrics = [
    {
      label: "总消耗",
      totals: usage,
      description: "当前会话主 Agent、子 Agent 与成功摘要的输入＋输出累计，不含提问建议。",
    },
    {
      label: "最近一轮",
      totals: usage?.latestTurn?.totals,
      description: "最近一轮所有模型请求的输入＋输出合计。" + (pending ? "随各次模型调用结束更新。" : ""),
    },
  ];
  const explanation = "统计主 Agent、子 Agent 和成功摘要的已报告用量。Cache 是输入中命中缓存的部分，已包含在输入中。"
    + (pending ? "子 Agent 结束后汇总。" : "")
    + "* 表示部分用量尚未汇总或历史记录不完整。";

  return <details className="chat-token-usage">
    <summary aria-label="展开 Token 用量">
      {metrics.map(({ label, totals, description }) => {
        const reported = Boolean(totals?.reportedCalls);
        const partial = totals != null && isPartial(totals);
        const value = totals && totals.reportedCalls > 0 ? totals.totalTokens.toLocaleString("zh-CN") : "—";
        const detail = !reported ? "尚无已报告用量。" : partial ? "部分用量缺失，仅显示已报告部分。" : "";
        return <span key={label} className="token-usage-metric" title={description + detail}>
          {label}<strong>{value}</strong>
          {partial && <small aria-label="仅已报告用量">*</small>}
        </span>;
      })}
      <span className="token-usage-unit">Tokens</span>
      <ChevronRight size={12} className="token-usage-chevron" aria-hidden="true" />
    </summary>
    <div className="token-usage-details">
      <table className="token-usage-table" aria-label="会话与最近一轮 Token 用量">
        <colgroup><col className="token-usage-scope-column" /><col /><col /><col /></colgroup>
        <thead>
          <tr>
            <th scope="col"><span className="token-usage-heading">范围
              <span className="token-usage-help" title={explanation} aria-label={explanation} tabIndex={0}>
                <Info size={12} aria-hidden="true" />
              </span>
            </span></th>
            <th scope="col" title="输入 Token，包含命中缓存的部分">输入</th>
            <th scope="col" title="输出 Token">输出</th>
            <th scope="col" title="命中缓存的输入 Token，已包含在输入中">Cache</th>
          </tr>
        </thead>
        <tbody>
          <UsageRow label="会话累计" totals={usage} />
          <UsageRow label="最近一轮" turn={usage?.latestTurn?.turn} totals={usage?.latestTurn?.totals} recent />
        </tbody>
      </table>
    </div>
  </details>;
}

function UsageRow({ label, totals, turn, recent = false }: {
  label: string; totals: TokenUsageTotals | null | undefined; turn?: number; recent?: boolean;
}) {
  const reported = Boolean(totals?.reportedCalls);
  const count = (value: number | null | undefined) => value == null ? "未提供" : value.toLocaleString("zh-CN");
  const input = reported ? count(totals?.inputTokens) : "—";
  const output = reported ? count(totals?.outputTokens) : "—";
  const cache = count(totals?.cacheReadTokens);
  return <tr className={recent ? "token-usage-recent-row" : undefined}>
    <th scope="row"><span className="token-usage-row-heading">{label}
      {turn != null && <small title={`第 ${turn} 轮`} aria-label={`第 ${turn} 轮`}>#{turn}</small>}
    </span></th>
    <td className={!reported ? "is-unreported" : undefined} title={input}>{input}</td>
    <td className={!reported ? "is-unreported" : undefined} title={output}>{output}</td>
    <td className={totals?.cacheReadTokens == null ? "is-unreported" : "token-usage-cache"} title={cache}>{cache}</td>
  </tr>;
}

function isPartial(usage: TokenUsageTotals) {
  return usage.reportedCalls < usage.calls || usage.legacyUntracked;
}
