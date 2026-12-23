import {
  ArrowUpRight,
  CheckCheck,
  LoaderCircle,
  Play,
  RefreshCw,
  Upload,
  XCircle,
} from "lucide-react";
import type {
  SubmissionState,
  ExecutionKind,
} from "../lib/useLeetcodeSubmission";
import { languageLabels } from "../data/problems";
import { SubmissionPerformance } from "./SubmissionPerformance";
import type { ReactNode } from "react";

export function SubmissionResult({
  state,
  slug,
  busy,
  signedIn,
  onSubmit,
  onResume,
  onLogin,
  onRefreshStatistics,
  kind = "submit",
  review,
}: {
  state?: SubmissionState;
  slug: string;
  busy: boolean;
  signedIn: boolean;
  onSubmit: () => void;
  onResume: () => void;
  onLogin: () => void;
  onRefreshStatistics?: () => void;
  kind?: ExecutionKind;
  review?: ReactNode;
}) {
  const running = kind === "run";
  const result = state?.result;
  const waiting = state?.phase === "submitting" || state?.phase === "judging";
  const link =
    state?.ticket && !running
      ? `https://leetcode.cn/submissions/detail/${state.ticket.submissionId}/`
      : `https://leetcode.cn/problems/${slug}/${running ? "" : "submissions/"}`;
  return (
    <div className="submission-result" aria-live="polite" aria-busy={waiting}>
      {!state ? (
        <div className="submission-empty">
          {running ? <Play size={19} /> : <Upload size={19} />}
          <span>
            {signedIn
              ? running
                ? "选择测试用例并运行后，在这里查看结果。"
                : "提交代码后，在这里查看力扣判题结果。"
              : running
                ? "登录力扣后即可运行示例。"
                : "登录力扣后即可在工作台提交代码。"}
          </span>
          <button
            className="submission-action"
            onClick={signedIn ? onSubmit : onLogin}
            disabled={busy}
          >
            {signedIn ? (running ? "选择测试用例" : "提交到力扣") : "登录力扣"}
          </button>
        </div>
      ) : (
        <>
          <div className="submission-heading">
            <strong
              className={
                result?.accepted
                  ? "submission-accepted"
                  : state.phase === "error" || result
                    ? "submission-failed"
                    : ""
              }
            >
              {waiting ? (
                <LoaderCircle size={15} className="submission-spinner" />
              ) : result?.accepted ? (
                <CheckCheck size={16} />
              ) : (
                <XCircle size={15} />
              )}
              {state.phase === "submitting"
                ? running
                  ? "正在发送到力扣…"
                  : "正在提交到力扣…"
                : state.phase === "judging"
                  ? running
                    ? "力扣运行中…"
                    : "力扣判题中…"
                  : result?.status || "请求未完成"}
            </strong>
            <span>{languageLabels[state.language]}</span>
            {running && state.ticket?.caseIndex !== undefined && <span>用例 {state.ticket.caseIndex + 1}</span>}
            {state.ticket && !running && (
              <span>#{state.ticket.submissionId}</span>
            )}
            <a href={link} target="_blank" rel="noreferrer">
              {running ? "在力扣打开" : "力扣记录"} <ArrowUpRight size={12} />
            </a>
          </div>
          {state.error && <p className="submission-error">{state.error}</p>}
          {state.phase === "error" && state.ticket && (
            <button
              className="submission-action"
              disabled={busy || !signedIn}
              onClick={onResume}
            >
              <RefreshCw size={12} />
              继续查询
            </button>
          )}
          {result && (
            <>
              <div className="submission-metrics">
                {result.passedCases !== null && result.totalCases !== null && (
                  <span>
                    通过用例{" "}
                    <b>
                      {result.passedCases} / {result.totalCases}
                    </b>
                  </span>
                )}
                {(running || !result.accepted) &&
                  result.runtime &&
                  result.runtime !== "N/A" && (
                    <span>
                      耗时 <b>{result.runtime}</b>
                    </span>
                  )}
                {(running || !result.accepted) &&
                  result.memory &&
                  result.memory !== "N/A" && (
                    <span>
                      内存 <b>{result.memory}</b>
                    </span>
                  )}
              </div>
              {!running && result.accepted && (
                <SubmissionPerformance
                  key={state.ticket?.submissionId}
                  state={state}
                  onRefresh={onRefreshStatistics}
                />
              )}
              <div className="submission-details">
                {[
                  ["错误信息", result.error],
                  ["输入", result.input],
                  ["实际输出", result.output],
                  ["预期输出", result.expected],
                  ["打印输出", result.stdout],
                ]
                  .filter(([, value]) => value.trim().length > 0)
                  .map(([label, value]) => (
                    <div key={label}>
                      <label>{label}</label>
                      <pre>{value}</pre>
                    </div>
                  ))}
              </div>
            </>
          )}
        </>
      )}
      {!running && review}
    </div>
  );
}
