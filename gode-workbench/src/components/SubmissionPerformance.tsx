import { useEffect, useRef, useState } from "react";
import { Clock3, Cpu, LoaderCircle, RefreshCw } from "lucide-react";
import type {
  DistributionPoint,
  SubmissionStatistics,
  SubmissionState,
} from "../lib/useLeetcodeSubmission";

function metricValue(text: string, kind: "runtime" | "memory") {
  const match = /^\s*([\d.]+)\s*(ms|s|kb|mb|gb)?\s*$/i.exec(text);
  if (!match) return null;
  const value = Number(match[1]);
  if (!Number.isFinite(value) || value < 0) return null;
  const unit = match[2]?.toLowerCase();
  return kind === "runtime"
    ? unit === "s"
      ? value * 1000
      : value
    : unit === "gb"
      ? value * 1024 * 1024
      : unit === "mb"
        ? value * 1024
        : value;
}

function Histogram({
  points,
  kind,
  current,
}: {
  points: DistributionPoint[];
  kind: "runtime" | "memory";
  current: number | null;
}) {
  const [hovered, setHovered] = useState<number | null>(null);
  const chart = useRef<SVGSVGElement>(null);
  const [width, setWidth] = useState(600);
  useEffect(() => {
    if (!chart.current) return;
    const observer = new ResizeObserver(([entry]) => {
      setWidth(Math.max(260, Math.round(entry.contentRect.width)));
    });
    observer.observe(chart.current);
    return () => observer.disconnect();
  }, [points.length]);
  if (!points.length)
    return <div className="performance-chart-empty">暂无分布数据</div>;
  const left = 43,
    right = 12,
    top = 22,
    bottom = 151;
  const plotWidth = width - left - right;
  const minimum = Math.min(...points.map((p) => p.min), current ?? Infinity);
  const maximum = Math.max(...points.map((p) => p.max), current ?? 0);
  const padding = minimum === maximum ? Math.max(0.5, minimum * 0.02) : 0;
  const start = Math.max(0, minimum - padding),
    end = maximum + padding;
  const span = Math.max(end - start, 1e-6);
  const x = (value: number) => left + ((value - start) / span) * plotWidth;
  const ceiling = Math.min(
    100,
    Math.max(5, Math.ceil(Math.max(...points.map((p) => p.percent)) / 5) * 5),
  );
  const y = (value: number) => bottom - (value / ceiling) * (bottom - top);
  const format = (value: number) =>
    `${(kind === "memory" ? value / 1024 : value).toLocaleString("zh-CN", { maximumFractionDigits: 2 })} ${kind === "memory" ? "MB" : "ms"}`;
  const active = hovered === null ? null : points[hovered];
  const label = kind === "runtime" ? "耗时分布" : "内存分布";
  return (
    <div className="performance-chart">
      <div className="performance-chart-heading">
        <span>{label}</span>
        {current !== null && (
          <span className="performance-current-key">
            <i />
            本次提交 {format(current)}
          </span>
        )}
      </div>
      <svg
        ref={chart}
        viewBox={`0 0 ${width} 180`}
        role="group"
        aria-label={label}
      >
        {[0, 1, 2, 3].map((index) => {
          const percent = (ceiling * index) / 3;
          return (
            <g key={index} className="performance-grid">
              <line
                x1={left}
                x2={width - right}
                y1={y(percent)}
                y2={y(percent)}
              />
              <text x={left - 7} y={y(percent) + 3} textAnchor="end">
                {Number(percent.toFixed(1))}%
              </text>
            </g>
          );
        })}
        {points.map((point, index) => {
          const fallbackWidth = Math.min(
            10,
            (plotWidth / points.length) * 0.75,
          );
          const barWidth =
            point.max > point.min
              ? Math.max(1, x(point.max) - x(point.min) - 1.5)
              : fallbackWidth;
          const barX =
            point.max > point.min
              ? x(point.min) + 0.75
              : Math.max(
                  left,
                  Math.min(
                    width - right - barWidth,
                    x(point.value) - barWidth / 2,
                  ),
                );
          const selected =
            current !== null &&
            (point.min === point.max
              ? Math.abs(point.value - current) < 0.001
              : current >= point.min && current < point.max);
          const caption = `${format(point.min)}${point.max !== point.min ? ` 至 ${format(point.max)}` : ""}：${point.percent.toFixed(2)}%`;
          return (
            <rect
              key={index}
              className={`performance-bar${selected ? " is-current" : ""}`}
              x={barX}
              y={y(point.percent)}
              width={barWidth}
              height={bottom - y(point.percent)}
              tabIndex={point.percent > 0 ? 0 : undefined}
              role="img"
              aria-label={caption}
              onMouseEnter={() => setHovered(index)}
              onMouseLeave={() => setHovered(null)}
              onFocus={() => setHovered(index)}
              onBlur={() => setHovered(null)}
            />
          );
        })}
        {current !== null && (
          <g className="performance-current" aria-hidden="true">
            <line x1={x(current)} x2={x(current)} y1={top - 6} y2={bottom} />
            <circle cx={x(current)} cy={top - 6} r={3} />
          </g>
        )}
        {Array.from({ length: width < 420 ? 3 : 5 }, (_, index) => index).map(
          (index, _, ticks) => {
            const value = start + (span * index) / (ticks.length - 1);
            return (
              <text
                className="performance-axis"
                key={index}
                x={x(value)}
                y={173}
                textAnchor={
                  index === 0
                    ? "start"
                    : index === ticks.length - 1
                      ? "end"
                      : "middle"
                }
              >
                {format(value)}
              </text>
            );
          },
        )}
      </svg>
      <div className="performance-chart-caption" aria-live="polite">
        {active
          ? `${format(active.min)}${active.max !== active.min ? ` 至 ${format(active.max)}` : ""} · ${active.percent.toFixed(2)}%`
          : "各区间通过提交的占比"}
      </div>
    </div>
  );
}

/** 正式提交与历史详情共用分布绘图及单位转换。 */
export function SubmissionDistribution({ kind, points, value }: {
  kind: "runtime" | "memory";
  points: DistributionPoint[];
  value: string;
}) {
  return <Histogram kind={kind} points={points} current={metricValue(value, kind)} />;
}

export function SubmissionPerformance({
  state,
  onRefresh,
}: {
  state: SubmissionState;
  onRefresh?: () => void;
}) {
  if (!state.result) return null;
  return (
    <SubmissionPerformancePanel
      runtime={state.result.runtime}
      memory={state.result.memory}
      statistics={state.statistics}
      loading={state.statisticsLoading}
      error={state.statisticsError}
      onRefresh={onRefresh}
    />
  );
}

/** 提交结果和历史记录共享完整的卡片、切换、加载状态与柱形图。 */
export function SubmissionPerformancePanel({
  runtime, memory, statistics, percentiles, loading, error, onRefresh,
}: {
  runtime: string;
  memory: string;
  statistics?: SubmissionStatistics;
  percentiles?: Pick<SubmissionStatistics, "runtimePercentile" | "memoryPercentile">;
  loading?: boolean;
  error?: string;
  onRefresh?: () => void;
}) {
  const [kind, setKind] = useState<"runtime" | "memory">("runtime");
  const items = [
    {
      kind: "runtime" as const,
      title: "执行用时",
      icon: Clock3,
      value: runtime,
      percentile: statistics?.runtimePercentile ?? percentiles?.runtimePercentile,
    },
    {
      kind: "memory" as const,
      title: "内存消耗",
      icon: Cpu,
      value: memory,
      percentile: statistics?.memoryPercentile ?? percentiles?.memoryPercentile,
    },
  ];
  return (
    <section className="submission-performance" aria-label="提交性能统计">
      <div className="performance-cards">
        {items.map((item) => (
          <button
            key={item.kind}
            className={`performance-card${kind === item.kind ? " is-selected" : ""}`}
            aria-pressed={kind === item.kind}
            onClick={() => setKind(item.kind)}
          >
            <span className="performance-card-title">
              <item.icon size={14} />
              {item.title}
            </span>
            <span className="performance-card-value">
              {item.value && item.value !== "N/A" ? item.value : "—"}
            </span>
            <span className="performance-percentile">
              {item.percentile != null ? (
                <>
                  击败 <b>{item.percentile.toFixed(2)}%</b>
                </>
              ) : (
                "击败比例暂无数据"
              )}
            </span>
          </button>
        ))}
      </div>
      {loading && (
        <div className="performance-notice" role="status">
          <LoaderCircle size={12} className="submission-spinner" />
          正在查询统计…
        </div>
      )}
      {!loading &&
        (error || statistics?.notice) && (
          <div className="performance-notice" role="status">
            <span>{error || statistics?.notice}</span>
            {onRefresh && (
              <button className="performance-refresh" onClick={onRefresh}>
                <RefreshCw size={12} />
                刷新统计
              </button>
            )}
          </div>
        )}
      {statistics && (
        <SubmissionDistribution
          key={kind}
          kind={kind}
          points={
            kind === "runtime"
              ? statistics.runtimeDistribution
              : statistics.memoryDistribution
          }
          value={kind === "runtime" ? runtime : memory}
        />
      )}
    </section>
  );
}
