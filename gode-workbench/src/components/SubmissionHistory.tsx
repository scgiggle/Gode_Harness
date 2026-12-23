import { ArrowLeft, Check, Copy, ExternalLink, LoaderCircle, RefreshCw } from "lucide-react";
import { useState } from "react";
import { copyText } from "../lib/clipboard";
import { useSubmissionHistory } from "../lib/useSubmissionHistory";
import { SubmissionPerformancePanel } from "./SubmissionPerformance";

export function SubmissionHistory({ accountSlug, slug, onLogin }: {
  accountSlug?: string;
  slug: string;
  onLogin: () => void;
}) {
  const history = useSubmissionHistory(accountSlug, slug);
  const { page, selected, detail } = history;
  const [copyStatus, setCopyStatus] = useState("");
  const { performance } = history;
  const failure = detail?.failure;
  const diagnostics = failure ? [
    ["编译错误", failure.compileError],
    ["运行错误", failure.runtimeError],
    ["最后执行的输入", failure.input],
    ["实际输出", failure.output],
    ["预期输出", failure.expected],
    ["打印输出", failure.stdout],
  ].filter(([label, value]) => value !== null && (value !== "" || label === "实际输出" || label === "预期输出")) : [];
  const desktop = Boolean(window.godeDesktop);
  const time = (timestamp: number | null) => timestamp
    ? new Date(timestamp * 1000).toLocaleString("zh-CN", { hour12: false }) : "—";
  if (!accountSlug) return <div className="submission-empty">
    <span>{desktop ? "登录力扣后查看历史提交。" : "请在桌面应用中查看提交记录。"}</span>
    {desktop && <button className="submission-action" onClick={onLogin}>登录力扣</button>}
  </div>;
  return <section className="submission-history" aria-label="力扣提交记录">
    <div className="submission-history-toolbar">
      {selected ? <>
        <button className="icon-button" aria-label="返回列表" data-tooltip="返回列表"
          onClick={() => { history.closeDetail(); setCopyStatus(""); }}>
          <ArrowLeft size={14} />
        </button>
        <strong className={selected.accepted ? "submission-accepted" : "submission-failed"}>{selected.status}</strong>
        <span className="submission-history-language">{detail?.language || selected.language}</span>
        <time className="submission-history-date">{time(selected.timestamp)}</time>
      </> : <>
        <span className="submission-history-count">{page ? `已加载 ${page.rows.length} 条` : ""}</span>
        <button className="icon-button" aria-label="刷新提交记录" data-tooltip="刷新提交记录"
          disabled={history.loading} onClick={() => void history.load(true)}>
          <RefreshCw size={13} />
        </button>
      </>}
      <a className="submission-history-official" target="_blank" rel="noreferrer"
        aria-label={selected ? "在力扣查看此提交" : "在力扣查看提交记录"}
        data-tooltip={selected ? `力扣提交 #${selected.id}` : "在力扣查看"}
        href={selected ? `https://leetcode.cn/submissions/detail/${selected.id}/`
          : `https://leetcode.cn/problems/${slug}/submissions/`}>
        <ExternalLink size={13} />
      </a>
    </div>
    {selected ? <div className="submission-history-detail" aria-busy={history.detailLoading}>
      {selected.accepted ? <SubmissionPerformancePanel
        key={selected.id}
        runtime={detail?.runtime || selected.runtime}
        memory={detail?.memory || selected.memory}
        statistics={performance.data}
        percentiles={detail}
        loading={performance.loading}
        error={performance.error}
        onRefresh={() => void history.refreshStatistics()}
      /> : <div className="submission-metrics">
        <span>耗时 <b>{detail?.runtime || selected.runtime || "—"}</b></span>
        <span>内存 <b>{detail?.memory || selected.memory || "—"}</b></span>
      </div>}
      {history.detailLoading && <p className="submission-history-notice" role="status"><LoaderCircle size={13} className="submission-spinner" />正在读取详情…</p>}
      {history.detailError && <div className="submission-history-notice" role="alert">
        <span>{history.detailError}</span><button className="submission-action" onClick={() => void history.open(selected)}>重试详情</button>
      </div>}
      {detail && <>
        {!detail.accepted && <div className="submission-history-failure">
          {failure?.passedCases != null && failure.totalCases != null && failure.totalCases > 0 &&
            <p className="submission-history-case-count">通过用例 <b>{failure.passedCases} / {failure.totalCases}</b></p>}
          {diagnostics.length > 0 ? <div className="submission-details">
            {diagnostics.map(([label, value]) => <div key={label}>
              <label className={label === "编译错误" || label === "运行错误" ? "submission-failed" : undefined}>{label}</label>
              <pre tabIndex={0}>{value === "" ? "（空）" : value}</pre>
            </div>)}
          </div> : <div className="submission-history-notice">
            <span>{detail.failureNotice || "力扣暂未返回详细错误信息，可在官网查看此提交。"}</span>
            {detail.failureNotice && <button className="submission-action" onClick={() => void history.open(selected)}>重试详情</button>}
          </div>}
          {failure?.truncated && <p className="submission-history-notice">错误详情过长，已截断；完整内容可在力扣查看。</p>}
        </div>}
        <div className="submission-history-code-heading"><span>代码{detail.codeTruncated ? "（已截断）" : ""}</span>
          <button className="icon-button" aria-label="复制代码"
            data-tooltip={copyStatus === `copied:${detail.id}` ? "已复制" : copyStatus === `failed:${detail.id}` ? "复制失败，请手动选择" : "复制代码"}
            onClick={async () => {
            try { await copyText(detail.code); setCopyStatus(`copied:${detail.id}`); }
            catch { setCopyStatus(`failed:${detail.id}`); }
          }}>{copyStatus === `copied:${detail.id}` ? <Check size={13} /> : <Copy size={13} />}</button>
        </div>
        <pre className="submission-history-code" tabIndex={0}><code>{detail.code || "（无代码）"}</code></pre>
      </>}
    </div> : <>
      {page && page.rows.length > 0 && <div className="submission-history-table" role="table" aria-label="历史提交列表">
        <div className="submission-history-columns" role="row"><span role="columnheader">结果 / 题目</span><span role="columnheader">语言</span><span role="columnheader">耗时 / 内存</span><span role="columnheader">提交时间</span></div>
        {page.rows.map(row => <div role="row" key={row.id}>
          <button className="submission-history-row" aria-label={`查看提交 ${row.id}：${row.title} ${row.status}`} onClick={() => { setCopyStatus(""); void history.open(row); }}>
            <span><strong className={row.accepted ? "submission-accepted" : "submission-failed"}>{row.status}</strong><small>{row.title}</small></span>
            <span>{row.language || "—"}</span><span>{row.runtime || "—"}<small>{row.memory || "—"}</small></span><time>{time(row.timestamp)}</time>
          </button>
        </div>)}
      </div>}
      {history.error && <p className="submission-history-notice" role="alert">{history.error}</p>}
      {!history.loading && !history.error && page?.rows.length === 0 && <p className="submission-history-notice">此题暂无提交记录。</p>}
      <div className="submission-history-footer">
        {history.loading ? <span role="status" aria-label="正在读取提交记录"><LoaderCircle size={15} className="submission-spinner" aria-hidden="true" /></span>
          : history.error ? <button className="submission-action" onClick={() => void history.retry()}>重试查询</button>
          : page?.hasMore ? <button className="submission-action" onClick={() => void history.load()}>加载更多</button>
          : page && page.rows.length > 0 ? <span>已加载全部记录</span> : null}
      </div>
    </>}
  </section>;
}
