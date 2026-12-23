import { useCallback, useEffect, useRef, useState } from "react";
import type { MistakeDetail, MistakePage, MistakeParams } from "./types";

export function learningError(cause: unknown) {
  const text = cause instanceof Error ? cause.message.replace(/^Error invoking remote method '[^']+': (Error: )?/, "") : "错题本请求失败";
  return /No handler registered/.test(text) ? "请重启桌面应用和后端，以启用错题本" : text;
}
export function useMistakeBook(owner: string, status: string, keyword: string) {
  const [page, setPage] = useState<MistakePage>();
  const [detail, setDetail] = useState<MistakeDetail>();
  const [error, setError] = useState("");
  const [loading, setLoading] = useState(false), [busy, setBusy] = useState(false);
  const alive = useRef(true), epoch = useRef(0), detailEpoch = useRef(0), writing = useRef(false);
  const selected = useRef("");
  const load = useCallback(async (offset = 0) => {
    const version = ++epoch.current; setLoading(true); setError("");
    try {
      if (!window.godeDesktop?.mistakeBook) throw new Error("请重启桌面应用以启用错题本");
      const result = await window.godeDesktop.mistakeBook("list", { owner, status, keyword, offset });
      if (!alive.current || version !== epoch.current) return;
      setPage(previous => ({ ...result, rows: offset && previous ? [...new Map([...previous.rows, ...result.rows].map(row => [row.id, row])).values()] : result.rows }));
    } catch (cause) { if (alive.current && version === epoch.current) setError(learningError(cause)); }
    finally { if (alive.current && version === epoch.current) setLoading(false); }
  }, [owner, status, keyword]);
  const open = useCallback(async (id: string, offset = 0) => {
    if (selected.current !== id) setDetail(undefined);
    selected.current = id; const version = ++detailEpoch.current; setLoading(true); setError("");
    try {
      const result = await window.godeDesktop!.mistakeBook("get", { owner, id, offset });
      if (!alive.current || version !== detailEpoch.current) return;
      setDetail(previous => ({ ...result, reviews: offset && previous?.entry.id === id
        ? [...new Map([...previous.reviews, ...result.reviews].map(row => [row.id, row])).values()] : result.reviews }));
    } catch (cause) { if (alive.current && version === detailEpoch.current) setError(learningError(cause)); }
    finally { if (alive.current && version === detailEpoch.current) setLoading(false); }
  }, [owner]);
  useEffect(() => {
    alive.current = true;
    const timer = setTimeout(() => void load(), 220);
    return () => { clearTimeout(timer); alive.current = false; epoch.current++; detailEpoch.current++; };
  }, [load]);
  useEffect(() => window.godeDesktop?.onLearningChanged(event => {
    if (!writing.current && event.kind === "mistakes" && event.owner === owner) {
      void load(); if (selected.current) void open(selected.current);
    }
  }), [owner, load, open]);
  async function command(action: "save" | "status" | "delete", params: Omit<MistakeParams, "owner">) {
    if (writing.current) return false;
    writing.current = true; setBusy(true); setError("");
    try {
      if (!window.godeDesktop?.mistakeBook) throw new Error("请重启桌面应用以启用错题本");
      await window.godeDesktop.mistakeBook(action, { ...params, owner });
      if (!alive.current) return false;
      if (action === "delete") { selected.current = ""; setDetail(undefined); }
      else if (selected.current) await open(selected.current);
      await load(); return true;
    } catch (cause) { if (alive.current) setError(learningError(cause)); return false; }
    finally { writing.current = false; if (alive.current) setBusy(false); }
  }
  function back() { selected.current = ""; detailEpoch.current++; setDetail(undefined); setError(""); }
  return { page, detail, error, loading, busy, load, open, command, back };
}
