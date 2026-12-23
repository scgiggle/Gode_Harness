import { useCallback, useEffect, useRef, useState } from "react";

export type LeetcodeProgress = "ac" | "notac";
export interface LeetcodeAccountState {
  revision?: number;
  user: { slug: string; username: string } | null;
  verified: boolean;
  syncing: boolean;
  syncMode?: "recent" | "full" | null;
  fullSyncRequired?: boolean;
  fullUpdatedAt?: string | null;
  fetched: number;
  total: number;
  resumeAvailable?: boolean;
  cooldownUntil?: number;
  error: string;
  loginOpen: boolean;
  updatedAt: string | null;
  progress: { slug: string; status: LeetcodeProgress }[];
}
const empty: LeetcodeAccountState = {
  user: null,
  verified: false,
  syncing: false,
  fetched: 0,
  total: 0,
  error: "",
  loginOpen: false,
  updatedAt: null,
  progress: [],
};

export function useLeetcodeAccount() {
  const [state, setState] = useState(empty);
  const [busy, setBusy] = useState(false);
  const [refresh, setRefresh] = useState(0);
  const generation = useRef(0);
  const automaticSync = useRef("");
  const loginRequested = useRef(false);
  const mounted = useRef(true);
  const current = useRef(empty);
  const latestRevision = useRef(-1);
  const applyState = useCallback((next: LeetcodeAccountState) => {
    if (next.revision !== undefined) {
      if (next.revision < latestRevision.current) return false;
      latestRevision.current = next.revision;
    }
    current.current = next;
    setState(next);
    return true;
  }, []);
  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
      generation.current++;
    };
  }, []);

  const action = useCallback(
    async (name: "login" | "confirm-login" | "sync" | "sync-full" | "logout") => {
      const bridge = window.godeDesktop?.leetcodeAccount;
      if (!bridge) return;
      const epoch = ++generation.current;
      setBusy(true);
      try {
        const next = await bridge(name);
        if (mounted.current && epoch === generation.current) {
          applyState(next);
          if (name === "login" && next.loginOpen) loginRequested.current = true;
          if ((name === "sync" || name === "sync-full") && next.user) {
            automaticSync.current = next.user.slug;
            loginRequested.current = false;
          }
          if (name === "logout") {
            automaticSync.current = "";
            loginRequested.current = false;
          }
        }
      } catch (e) {
        if (mounted.current && epoch === generation.current)
          setState((old) => ({
            ...old,
            error:
              e instanceof Error
                ? e.message.replace(
                    /^Error invoking remote method '[^']+': (Error: )?/,
                    "",
                  )
                : "账号请求失败，请重试",
          }));
      } finally {
        if (mounted.current && epoch === generation.current) {
          setBusy(false);
          setRefresh((value) => value + 1);
        }
      }
    },
    [applyState],
  );

  useEffect(
    () =>
      window.godeDesktop?.onLeetcodeAccount?.((next) => {
        if (!mounted.current) return;
        const previous = current.current;
        if (
          applyState(next) &&
          (previous.user?.slug !== next.user?.slug ||
            previous.loginOpen !== next.loginOpen)
        )
          setRefresh((value) => value + 1);
      }),
    [applyState],
  );

  useEffect(() => {
    const bridge = window.godeDesktop?.leetcodeAccount;
    if (!bridge || busy) return;
    let cancelled = false;
    let pending = false;
    let timer: ReturnType<typeof setTimeout>;
    const epoch = generation.current;
    const poll = async () => {
      if (pending || cancelled) return;
      pending = true;
      try {
        const next = await bridge("status");
        if (cancelled || epoch !== generation.current) return;
        if (!applyState(next)) {
          timer = setTimeout(
            poll,
            current.current.loginOpen || current.current.syncing ? 2000 : 60000,
          );
          return;
        }
        if (
          next.user &&
          next.verified &&
          !next.syncing &&
          (loginRequested.current ||
            automaticSync.current !== next.user.slug)
        ) {
          loginRequested.current = false;
          automaticSync.current = next.user.slug;
          void action("sync");
          return;
        }
        // Poll during login/sync; check expiry on focus and periodically when idle.
        timer = setTimeout(poll, next.loginOpen || next.syncing ? 2000 : 60000);
      } catch {
        if (cancelled || epoch !== generation.current) return;
        setState((old) => ({
          ...old,
          verified: false,
          error: "力扣账号连接失败，请重试",
        }));
        timer = setTimeout(poll, 15000);
      } finally {
        pending = false;
      }
    };
    const onFocus = () => {
      clearTimeout(timer);
      timer = setTimeout(poll, 100);
    };
    void poll();
    window.addEventListener("focus", onFocus);
    return () => {
      cancelled = true;
      clearTimeout(timer);
      window.removeEventListener("focus", onFocus);
    };
  }, [refresh, busy, action, applyState]);
  return {
    ...state,
    busy,
    supported: Boolean(window.godeDesktop?.leetcodeAccount),
    login: () => action("login"),
    confirmLogin: () => action("confirm-login"),
    sync: () => action("sync"),
    syncFull: () => action("sync-full"),
    logout: () => action("logout"),
  };
}

export type LeetcodeAccount = ReturnType<typeof useLeetcodeAccount>;
