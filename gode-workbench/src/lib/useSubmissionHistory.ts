import { useCallback, useEffect, useRef, useState } from "react";
import type { SubmissionStatistics } from "./useLeetcodeSubmission";

export interface HistoricalSubmission {
  id: string;
  slug: string;
  title: string;
  language: string;
  status: string;
  accepted: boolean;
  runtime: string;
  memory: string;
  timestamp: number | null;
}
export interface SubmissionHistoryPage {
  accountSlug: string;
  rows: HistoricalSubmission[];
  hasMore: boolean;
  nextOffset: number;
  lastKey: string;
}
export interface HistoricalSubmissionDetail extends HistoricalSubmission {
  accountSlug: string;
  code: string;
  codeTruncated: boolean;
  runtimePercentile: number | null;
  memoryPercentile: number | null;
  failure: SubmissionFailureDetail | null;
  failureNotice: string;
}
export interface SubmissionFailureDetail {
  compileError: string | null;
  runtimeError: string | null;
  input: string | null;
  output: string | null;
  expected: string | null;
  stdout: string | null;
  passedCases: number | null;
  totalCases: number | null;
  truncated: boolean;
}
export interface HistoricalSubmissionStatistics extends SubmissionStatistics {
  accountSlug: string;
  submissionId: string;
}
interface PerformanceState {
  data?: HistoricalSubmissionStatistics;
  loading: boolean;
  error?: string;
}
function errorMessage(cause: unknown) {
  return cause instanceof Error
    ? cause.message.replace(/^Error invoking remote method '[^']+': (Error: )?/, "")
    : "读取提交记录失败，请重试";
}

/** 面板实例按账号隔离；分页失败保留已有记录，重试原分页。 */
export function useSubmissionHistory(accountSlug: string | undefined, slug: string) {
  const [page, setPage] = useState<SubmissionHistoryPage>();
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState("");
  const [selected, setSelected] = useState<HistoricalSubmission>();
  const [detail, setDetail] = useState<HistoricalSubmissionDetail>();
  const [detailLoading, setDetailLoading] = useState(false);
  const [detailError, setDetailError] = useState("");
  const [performance, setPerformance] = useState<PerformanceState>({ loading: false });
  const statisticsBusy = useRef(false);
  const generation = useRef(0);
  const detailGeneration = useRef(0);
  const busy = useRef(false);
  const currentPage = useRef<SubmissionHistoryPage | undefined>(undefined);
  const retryRefresh = useRef(true);

  const load = useCallback(async (refresh = false) => {
    const bridge = window.godeDesktop?.leetcodeSubmission;
    if (!bridge || !accountSlug || busy.current) return;
    const previous = refresh ? undefined : currentPage.current;
    if (!refresh && previous && !previous.hasMore) return;
    const epoch = generation.current;
    retryRefresh.current = refresh;
    busy.current = true;
    setLoading(true);
    setError("");
    if (refresh) {
      statisticsBusy.current = false;
      setPerformance({ loading: false });
      detailGeneration.current++;
      setSelected(undefined);
      setDetail(undefined);
      setDetailLoading(false);
      setDetailError("");
    }
    try {
      const next = await bridge("history", {
        accountSlug, slug,
        offset: previous?.nextOffset ?? 0,
        lastKey: previous?.lastKey ?? "",
      });
      if (epoch !== generation.current || next.accountSlug !== accountSlug) return;
      const merged = {
        ...next,
        rows: [...new Map([...(previous?.rows ?? []), ...next.rows].map(row => [row.id, row])).values()],
      };
      currentPage.current = merged;
      setPage(merged);
    } catch (cause) {
      if (epoch === generation.current) setError(errorMessage(cause));
    } finally {
      if (epoch === generation.current) {
        busy.current = false;
        setLoading(false);
      }
    }
  }, [accountSlug, slug]);

  useEffect(() => {
    generation.current++;
    detailGeneration.current++;
    busy.current = false;
    currentPage.current = undefined;
    setPage(undefined);
    setSelected(undefined);
    setDetail(undefined);
    setDetailError("");
    statisticsBusy.current = false;
    setPerformance({ loading: false });
    setDetailLoading(false);
    setLoading(false);
    setError("");
    void load(true);
    return () => { generation.current++; detailGeneration.current++; };
  }, [load]);

  async function loadStatistics(value: HistoricalSubmissionDetail, epoch = detailGeneration.current) {
    const bridge = window.godeDesktop?.leetcodeSubmission;
    if (!bridge || !accountSlug || !value.accepted || statisticsBusy.current) return;
    statisticsBusy.current = true;
    setPerformance(previous => ({ ...previous, loading: true, error: undefined }));
    try {
      const data = await bridge("history-statistics", { accountSlug, submissionId: value.id });
      if (epoch === detailGeneration.current && data.accountSlug === accountSlug && data.submissionId === value.id)
        setPerformance({ data, loading: false });
    } catch (cause) {
      if (epoch === detailGeneration.current) {
        const message = errorMessage(cause);
        const error = message.includes("不支持的力扣提交操作") || message.includes("No handler registered")
          ? "桌面统计接口尚未加载，请完全退出并重启桌面应用。"
          : message;
        setPerformance(previous => ({ ...previous, loading: false, error }));
      }
    } finally {
      if (epoch === detailGeneration.current) statisticsBusy.current = false;
    }
  }
  async function open(row: HistoricalSubmission) {
    const bridge = window.godeDesktop?.leetcodeSubmission;
    if (!bridge || !accountSlug) return;
    const epoch = ++detailGeneration.current;
    statisticsBusy.current = false;
    setPerformance({ loading: false });
    setSelected(row);
    setDetail(undefined);
    setDetailError("");
    setDetailLoading(true);
    try {
      const value = await bridge("history-detail", { submissionId: row.id, accountSlug });
      if (epoch === detailGeneration.current && value.accountSlug === accountSlug) {
        setDetail(value);
        void loadStatistics(value, epoch);
      }
    } catch (cause) {
      if (epoch === detailGeneration.current) setDetailError(errorMessage(cause));
    } finally {
      if (epoch === detailGeneration.current) setDetailLoading(false);
    }
  }
  function closeDetail() {
    detailGeneration.current++;
    statisticsBusy.current = false;
    setPerformance({ loading: false });
    setSelected(undefined);
    setDetail(undefined);
    setDetailLoading(false);
    setDetailError("");
  }
  return { page, loading, error, selected, detail, detailLoading, detailError, performance, load, open, closeDetail,
    refreshStatistics: () => detail && loadStatistics(detail),
    retry: () => load(retryRefresh.current) };
}
