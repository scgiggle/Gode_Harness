/** 只将官方题目详情链接转换为工作台导航，其他链接保持原行为。 */
export function problemSlugFromHref(href: string): string | null {
  try {
    const url = new URL(href);
    if (url.protocol !== "https:" || url.username || url.password || url.port
        || !["leetcode.cn", "www.leetcode.cn", "leetcode.com", "www.leetcode.com"].includes(url.hostname)) return null;
    return /^\/problems\/([a-zA-Z0-9-]{1,180})(?:\/(?:description\/)?)?$/.exec(url.pathname)?.[1] ?? null;
  } catch {
    return null;
  }
}
