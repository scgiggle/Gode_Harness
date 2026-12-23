const STATISTICS_QUERY = `query submissionPerformance($submissionId: ID!) {
  submissionDetail(submissionId: $submissionId) {
    runtimePercentile memoryPercentile
  }
}`;

function number(value) {
  if (typeof value !== "number" && typeof value !== "string") return null;
  if (typeof value === "string" && !value.trim()) return null;
  const parsed = Number(value);
  return Number.isFinite(parsed) && parsed >= 0 ? parsed : null;
}

function percentile(value) {
  const parsed = number(value);
  return parsed !== null && parsed <= 100 ? parsed : null;
}

/** 官网优先使用合并后的区间；旧返回只有 JSON 字符串时仍可读取。 */
function distribution(data, kind) {
  if (
    !data ||
    data.should_show_result === false ||
    (kind === "memory" && data.enable_memory_distribution === false)
  )
    return [];
  let source = data.merged_distribution;
  if (!Array.isArray(source) || !source.length) {
    try {
      const formatted = data[`${kind}_distribution_formatted`];
      const parsed =
        typeof formatted === "string" ? JSON.parse(formatted) : formatted;
      source = parsed?.distribution?.map(([value, percent]) => ({
        displayed_value: value,
        min_value: value,
        max_value: value,
        percent,
      }));
    } catch {
      return [];
    }
  }
  if (!Array.isArray(source) || source.length > 10000) return [];
  const points = source
    .flatMap((point) => {
      const value = number(point?.displayed_value);
      const min = number(point?.min_value);
      const max = number(point?.max_value);
      const percent = percentile(point?.percent);
      return value !== null &&
        min !== null &&
        max !== null &&
        percent !== null &&
        min <= value &&
        value <= max
        ? [{ value, min, max, percent }]
        : [];
    })
    .sort((a, b) => a.min - b.min || a.value - b.value);
  // 限制跨 IPC 的点数，合并区间时保留总占比。
  const stride = Math.ceil(points.length / 100);
  if (stride <= 1) return points;
  const merged = [];
  for (let i = 0; i < points.length; i += stride) {
    const group = points.slice(i, i + stride);
    const min = group[0].min,
      max = Math.max(...group.map((p) => p.max));
    merged.push({
      value: (min + max) / 2,
      min,
      max,
      percent: Math.min(
        100,
        group.reduce((sum, p) => sum + p.percent, 0),
      ),
    });
  }
  return merged;
}

function normalizeStatistics(detail, runtime, memory, fallback = {}) {
  return {
    runtimePercentile:
      percentile(detail?.runtimePercentile) ??
      percentile(fallback.runtimePercentile),
    memoryPercentile:
      percentile(detail?.memoryPercentile) ??
      percentile(fallback.memoryPercentile),
    runtimeDistribution: distribution(runtime, "runtime"),
    memoryDistribution: distribution(memory, "memory"),
  };
}

module.exports = { STATISTICS_QUERY, normalizeStatistics };
