import { useEffect, useRef, useState } from "react";
import type { Language, Problem } from "../data/problems";

export type ExecutionKind = "run" | "submit";

export interface SubmissionTicket {
  submissionId: string;
  slug: string;
  title: string;
  language: Language;
  accountSlug: string;
  submittedAt: string;
  kind: ExecutionKind;
  caseIndex?: number;
}
export interface JudgmentResult {
  accepted: boolean;
  statusCode: number;
  status: string;
  runtime: string;
  memory: string;
  passedCases: number | null;
  totalCases: number | null;
  input: string;
  output: string;
  expected: string;
  error: string;
  stdout: string;
}
export interface DistributionPoint {
  value: number;
  min: number;
  max: number;
  percent: number;
}
export interface SubmissionStatistics {
  runtimePercentile: number | null;
  memoryPercentile: number | null;
  runtimeDistribution: DistributionPoint[];
  memoryDistribution: DistributionPoint[];
  notice: string;
}
export type SubmissionCheck = SubmissionTicket &
  ({ state: "pending" } | { state: "done"; result: JudgmentResult });
export interface SubmissionState {
  /** 当次发给力扣的代码快照；查询重试不能改成编辑器最新代码。 */
  submittedCode?: string;
  problemSnapshot?: Problem;
  kind: ExecutionKind;
  phase: "submitting" | "judging" | "done" | "error";
  language: Language;
  ticket?: SubmissionTicket;
  result?: JudgmentResult;
  error?: string;
  statistics?: SubmissionStatistics;
  statisticsLoading?: boolean;
  statisticsError?: string;
}

/** 按题保存本次打开期间的结果；切题不停止判题，查询失败只重查原编号。 */
export function useLeetcodeSubmission(accountSlug?: string) {
  const [entries, setEntries] = useState<Record<string, SubmissionState>>({});
  const [busy, setBusy] = useState(false);
  const [activeKind, setActiveKind] = useState<ExecutionKind | null>(null);
  const pending = useRef(false);
  const mounted = useRef(false);
  const generation = useRef(0);
  const current = useRef(entries);
  useEffect(() => {
    mounted.current = true;
    generation.current++;
    current.current = {};
    setEntries({});
    return () => {
      mounted.current = false;
      generation.current++;
    };
  }, [accountSlug]);

  async function loadStatistics(
    ticket: SubmissionTicket,
    epoch = generation.current,
  ) {
    const key = `submit:${ticket.slug}`;
    const valid = () =>
      mounted.current &&
      epoch === generation.current &&
      current.current[key]?.ticket?.submissionId === ticket.submissionId;
    const update = (patch: Partial<SubmissionState>) => {
      if (!valid()) return;
      current.current = {
        ...current.current,
        [key]: { ...current.current[key], ...patch },
      };
      setEntries(current.current);
    };
    if (!valid() || current.current[key].statisticsLoading) return;
    update({ statisticsLoading: true, statisticsError: undefined });
    try {
      const bridge = window.godeDesktop?.leetcodeSubmission;
      if (!bridge) throw new Error("桌面统计接口未加载，请重启桌面应用");
      const statistics = await bridge("statistics", {
        submissionId: ticket.submissionId,
      });
      update({ statistics, statisticsLoading: false });
    } catch {
      update({
        statisticsLoading: false,
        statisticsError: "统计查询失败，可稍后刷新。",
      });
    }
  }

  async function start(
    kind: ExecutionKind,
    slug: string,
    language: Language,
    code?: string,
    ticket?: SubmissionTicket,
    input?: string,
    problemSnapshot?: Problem,
    caseIndex?: number,
  ) {
    const bridge = window.godeDesktop?.leetcodeSubmission;
    if (pending.current) return;
    pending.current = true;
    setBusy(true);
    setActiveKind(kind);
    const epoch = generation.current;
    const submittedCode = code ?? current.current[`${kind}:${slug}`]?.submittedCode;
    const submittedProblem = problemSnapshot ?? current.current[`${kind}:${slug}`]?.problemSnapshot;
    const valid = () => mounted.current && epoch === generation.current;
    const update = (next: SubmissionState) => {
      if (!valid()) return;
      current.current = { ...current.current, [`${kind}:${slug}`]: { ...next, submittedCode, problemSnapshot: submittedProblem } };
      setEntries(current.current);
    };
    update({
      kind,
      phase: ticket ? "judging" : "submitting",
      language,
      ticket,
    });
    try {
      if (!bridge)
        throw new Error(
          window.godeDesktop
            ? "桌面提交接口未加载，请完全关闭桌面窗口，在终端停止旧服务后重新运行 npm run dev；只刷新页面不会更新主进程。"
            : "请在 Gode 桌面应用中提交到力扣。",
        );
      if (!accountSlug)
        throw new Error("未取得力扣账号标识，请检查登录状态后重试。");
      if (!ticket)
        ticket = await bridge(kind, { slug, language, code: code!, input, ...(kind === "run" ? { caseIndex } : {}) });
      if (!valid()) return;
      if (ticket.accountSlug !== accountSlug)
        throw new Error("提交账号已变化，请重新确认力扣登录状态");
      update({ kind, phase: "judging", language, ticket });
      const deadline = Date.now() + 120000;
      while (valid()) {
        if (Date.now() >= deadline)
          throw new Error("判题仍未结束，可继续查询此提交，无需重新提交代码");
        const next = await bridge("check", {
          submissionId: ticket.submissionId,
          kind,
        });
        if (!valid()) return;
        if (next.state === "done") {
          update({
            kind,
            phase: "done",
            language,
            ticket,
            result: next.result,
          });
          if (kind === "submit" && next.result.accepted)
            void loadStatistics(ticket, epoch);
          return;
        }
        await new Promise((resolve) => setTimeout(resolve, 1500));
      }
    } catch (cause) {
      update({
        kind,
        phase: "error",
        language,
        ticket,
        error:
          cause instanceof Error
            ? cause.message.replace(
                /^Error invoking remote method '[^']+': (Error: )?/,
                "",
              )
            : "力扣提交或查询失败",
      });
    } finally {
      pending.current = false;
      if (mounted.current) {
        setBusy(false);
        setActiveKind(null);
      }
    }
  }
  return {
    entries,
    busy,
    activeKind,
    entry: (slug: string, kind: ExecutionKind = "submit") =>
      entries[`${kind}:${slug}`],
    submit: (slug: string, language: Language, code: string, problem?: Problem) =>
      start("submit", slug, language, code, undefined, undefined, problem),
    run: (slug: string, language: Language, code: string, caseIndex: number) =>
      start("run", slug, language, code, undefined, undefined, undefined, caseIndex),
    refreshStatistics: (slug: string) => {
      const entry = current.current[`submit:${slug}`];
      if (entry?.ticket && entry.result?.accepted)
        return loadStatistics(entry.ticket);
    },
    resume: (slug: string, kind: ExecutionKind = "submit") => {
      const previous = current.current[`${kind}:${slug}`];
      if (previous?.ticket)
        return start(kind, slug, previous.language, undefined, previous.ticket);
    },
  };
}
