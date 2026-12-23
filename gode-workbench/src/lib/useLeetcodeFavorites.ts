import { useCallback, useEffect, useRef, useState } from "react";
import { readStored, writeStored } from "./storage";

export interface LeetcodeFavoritesSnapshot {
  accountSlug: string;
  slugs: string[];
  updatedAt: string;
}
interface FavoritesState {
  owner: string;
  slugs: string[];
  ready: boolean;
  loading: boolean;
  saving: boolean;
  error: string;
}
const initial: FavoritesState = { owner: "", slugs: [], ready: false, loading: false, saving: false, error: "" };
const cacheKey = (slug: string) => `bookmarks.leetcode:${slug}`;
const messageOf = (cause: unknown) => cause instanceof Error
  ? cause.message.replace(/^Error invoking remote method '[^']+': (Error: )?/, "") : "同步力扣收藏失败，请重试";

/** 云端快照按账号缓存；完整查询和写入成功后才更新界面，失败保留上次快照。 */
export function useLeetcodeFavorites(accountSlug: string | undefined, verified: boolean) {
  const [state, setState] = useState(initial);
  const epoch = useRef(0);
  const busy = useRef(false);
  const lastLoaded = useRef(0);
  const supported = Boolean(window.godeDesktop?.leetcodeFavorites);
  const accept = useCallback((value: LeetcodeFavoritesSnapshot) => {
    writeStored(cacheKey(value.accountSlug), value.slugs);
    lastLoaded.current = Date.now();
    setState({ owner: value.accountSlug, slugs: value.slugs, ready: true, loading: false, saving: false, error: "" });
  }, []);

  const refresh = useCallback(async () => {
    if (!accountSlug || !verified || busy.current) return;
    const bridge = window.godeDesktop?.leetcodeFavorites;
    if (!bridge) {
      setState(old => ({ ...old, error: "桌面收藏接口未加载，请完全退出并重启桌面应用" }));
      return;
    }
    const version = epoch.current;
    busy.current = true;
    setState(old => ({ ...old, loading: true, error: "" }));
    try {
      const value = await bridge("list", { accountSlug });
      if (version === epoch.current && value.accountSlug === accountSlug) accept(value);
    } catch (cause) {
      if (version === epoch.current) setState(old => ({ ...old, error: messageOf(cause) }));
    } finally {
      if (version === epoch.current) {
        busy.current = false;
        setState(old => ({ ...old, loading: false }));
      }
    }
  }, [accountSlug, verified, accept]);

  useEffect(() => {
    epoch.current++; busy.current = false; lastLoaded.current = 0;
    const cache = accountSlug ? readStored<unknown>(cacheKey(accountSlug), []) : [];
    const slugs = Array.isArray(cache) ? [...new Set(cache.filter((item): item is string =>
      typeof item === "string" && /^[a-zA-Z0-9_-]{1,240}$/.test(item)))] : [];
    setState({ ...initial, owner: accountSlug || "", slugs });
    void refresh();
    const focus = () => { if (Date.now() - lastLoaded.current > 30000) void refresh(); };
    window.addEventListener("focus", focus);
    return () => { epoch.current++; window.removeEventListener("focus", focus); };
  }, [accountSlug, verified, refresh]);

  async function setFavorite(problemSlug: string, favorited: boolean): Promise<string> {
    if (!accountSlug || !verified) return "请先确认力扣登录状态";
    if (busy.current) return "收藏正在同步，请稍候";
    if (!state.ready) { await refresh(); return "已尝试刷新收藏，请确认当前收藏状态后再操作"; }
    const bridge = window.godeDesktop?.leetcodeFavorites;
    if (!bridge) return "桌面收藏接口未加载，请重启桌面应用";
    const version = epoch.current;
    busy.current = true;
    setState(old => ({ ...old, saving: true, error: "" }));
    try {
      const value = await bridge("set", { accountSlug, problemSlug, favorited });
      if (version !== epoch.current || value.accountSlug !== accountSlug) return "";
      accept(value);
      return favorited ? "已同步到力扣收藏" : "已取消力扣收藏";
    } catch (cause) {
      if (version !== epoch.current) return "";
      const error = messageOf(cause);
      setState(old => ({ ...old, error }));
      return error;
    } finally {
      if (version === epoch.current) { busy.current = false; setState(old => ({ ...old, saving: false })); }
    }
  }
  // 账号切换后的首次渲染也不展示上一账号的收藏。
  const current = state.owner === accountSlug ? state : { ...initial, owner: accountSlug || "" };
  return { ...current, supported, refresh, setFavorite };
}
