export const leetcodeImageHosts = new Set([
  "pic.leetcode.cn", "pic.leetcode-cn.com", "assets.leetcode.cn",
  "assets.leetcode.com", "assets.leetcode-cn.com", "static.leetcode-cn.com",
]);

export function leetcodeImageUrl(value: string | undefined, base = "https://leetcode.cn/") {
  if (!value) return undefined;
  try {
    const url = new URL(value, base);
    return url.protocol === "https:" && !url.username && !url.password && leetcodeImageHosts.has(url.hostname)
      ? url.href : undefined;
  } catch { return undefined; }
}

export type SolutionVideoReference = { uuid: string; src?: never } | { src: string; uuid?: never };
export function solutionVideoReference(value: string): SolutionVideoReference | undefined {
  if (/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(value)) return { uuid: value };
  try {
    const url = new URL(value, "https://leetcode.cn/");
    if (url.protocol === "https:" && !url.username && !url.password &&
      (leetcodeImageHosts.has(url.hostname) || ["video.leetcode.cn", "video.leetcode-cn.com"].includes(url.hostname)) && /\.(mp4|webm|mov)$/i.test(url.pathname))
      return { src: url.href };
  } catch { /* 不是有效的视频引用。 */ }
  return undefined;
}
