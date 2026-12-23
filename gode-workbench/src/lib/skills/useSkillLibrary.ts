import { useCallback, useEffect, useRef, useState } from "react";
import type { SkillCatalog, SkillDefinition } from "./types";

/** 目录不读取正文；选中条目才请求正文。请求序号隔离刷新、切换与卸载。 */
export function useSkillLibrary() {
  const [catalog, setCatalog] = useState<SkillCatalog>({ skills: [], complete: true });
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState("");
  const [selected, setSelected] = useState<string | null>(null);
  const [detail, setDetail] = useState<SkillDefinition>();
  const [detailLoading, setDetailLoading] = useState(false);
  const [detailError, setDetailError] = useState("");
  const [revision, setRevision] = useState(0);
  const [busy, setBusy] = useState(false);
  const alive = useRef(true), mutating = useRef(false), selectedRef = useRef(selected);
  selectedRef.current = selected;
  const catalogRequest = useRef(0);
  const detailRequest = useRef(0);

  const refresh = useCallback(async () => {
    const request = ++catalogRequest.current;
    setLoading(true);
    try {
      if (!window.godeDesktop?.skills) throw new Error("请重启桌面和新版后端后使用 Skill 库");
      const next = await window.godeDesktop.skills("list");
      if (request !== catalogRequest.current) return;
      setCatalog(next); setError(""); setRevision(value => value + 1);
    } catch (failure) {
      if (request === catalogRequest.current) setError(failure instanceof Error ? failure.message : "Skill 库加载失败");
    } finally { if (request === catalogRequest.current) setLoading(false); }
  }, []);

  useEffect(() => {
    alive.current = true;
    void refresh();
    let timer: ReturnType<typeof setTimeout> | undefined;
    const changed = () => { clearTimeout(timer); timer = setTimeout(() => void refresh(), 150); };
    const focus = () => { if (document.visibilityState === "visible") changed(); };
    const poll = setInterval(() => { if (document.visibilityState === "visible") void refresh(); }, 15000);
    const off = window.godeDesktop?.onChatEvent(event => {
      if (event.type === "tool" && event.name === "write_skill" && event.status !== "running") changed();
    });
    window.addEventListener("focus", focus);
    return () => {
      alive.current = false;
      ++catalogRequest.current; ++detailRequest.current;
      clearInterval(poll); clearTimeout(timer); off?.(); window.removeEventListener("focus", focus);
    };
  }, [refresh]);

  useEffect(() => {
    const request = ++detailRequest.current;
    if (!selected) { setDetail(undefined); setDetailError(""); setDetailLoading(false); return; }
    setDetailLoading(true); setDetailError("");
    void (async () => {
      try {
        if (!window.godeDesktop?.skills) throw new Error("Skill 库未连接，请重启桌面");
        const next = await window.godeDesktop.skills("get", { name: selected });
        if (request === detailRequest.current) setDetail(next);
      } catch (failure) {
        if (request === detailRequest.current) { setDetail(undefined); setDetailError(failure instanceof Error ? failure.message : "Skill 正文加载失败"); }
      } finally { if (request === detailRequest.current) setDetailLoading(false); }
    })();
    return () => { if (request === detailRequest.current) ++detailRequest.current; };
  }, [selected, revision]);

  const open = (name: string | null) => { setDetail(undefined); setSelected(name); };
  async function change(action: "enable" | "disable" | "remove", name: string) {
    if (mutating.current) return false;
    mutating.current = true; setBusy(true); setError("");
    try {
      if (!window.godeDesktop?.skills) throw new Error("Skill 库未连接，请重启桌面");
      await window.godeDesktop.skills(action, { name });
      if (!alive.current) return false;
      if (action === "remove" && selectedRef.current === name) open(null);
      await refresh();
      return true;
    } catch (failure) {
      if (alive.current) {
        await refresh();
        if (alive.current) setError(failure instanceof Error ? failure.message : "Skill 操作失败，请刷新核对");
      }
      return false;
    } finally {
      mutating.current = false;
      if (alive.current) setBusy(false);
    }
  }
  return { ...catalog, loading, error, refresh, selected, open, detail, detailLoading, detailError, busy, change };
}
