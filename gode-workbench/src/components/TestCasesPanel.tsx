import { LoaderCircle, Play } from "lucide-react";
import type { Problem } from "../data/problems";

/** 在用例旁运行当前所选示例；实际输入由主进程按编号读取力扣官方数据。 */
export function TestCasesPanel({ problem, caseIndex, onSelect, onRun, disabled, running }: {
  problem: Pick<Problem, "examples" | "detailState">;
  caseIndex: number;
  onSelect: (index: number) => void;
  onRun: () => void;
  disabled: boolean;
  running: boolean;
}) {
  const selected = problem.examples[caseIndex] ? caseIndex : 0;
  const current = problem.examples[selected];
  if (!current) return <div className="catalog-detail-notice">
    {problem.detailState === "loading" ? "正在加载题目…" : "此题暂无可提取的测试用例，请查看题目描述。"}
  </div>;
  return <>
    <div className="case-toolbar">
      <div className="case-tabs" role="group" aria-label="选择测试用例">
        {problem.examples.map((_, index) => <button key={index}
          className={selected === index ? "active" : ""} aria-pressed={selected === index}
          onClick={() => onSelect(index)}><span />用例 {index + 1}</button>)}
      </div>
      <button className="icon-button case-run" aria-label={`运行用例 ${selected + 1}`}
        data-tooltip={`运行用例 ${selected + 1} (Ctrl+Enter)`} disabled={disabled}
        onClick={onRun}>
        {running ? <LoaderCircle size={14} className="submission-spinner" /> : <Play size={14} strokeWidth={1.8} />}
      </button>
    </div>
    <div className="case-values">
      <div><label>输入</label><code>{current.input}</code></div>
      <div><label>预期输出</label><code>{current.output}</code></div>
    </div>
  </>;
}
