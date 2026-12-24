import { useCallback, useEffect, useRef, useState } from "react";

export interface LeetcodeNote {
  id: string;
  content: string;
  summary: string;
  updatedAt: string;
  version: string;
}
export interface LeetcodeNotePage {
  accountSlug: string;
  problemSlug: string;
  rows: LeetcodeNote[];
  total: number;
  nextOffset: number;
  hasMore: boolean;
  uncertainWrites?: string[];
}
export interface LeetcodeNoteSave {
  accountSlug: string;
  problemSlug: string;
  status: "saved" | "conflict";
  note: LeetcodeNote;
  recovered?: boolean;
}
export type LeetcodeNoteReconcile = LeetcodeNoteSave | { accountSlug: string; problemSlug: string; status: "unresolved" };
export interface NoteSaveParams {
  accountSlug: string;
  problemSlug: string;
  content: string;
  noteId?: string;
  baseVersion?: string;
}
export interface NoteDeleteParams {
  accountSlug: string;
  problemSlug: string;
  noteId: string;
  baseVersion: string;
}
export type LeetcodeNoteDelete = {
  accountSlug: string;
  problemSlug: string;
} & ({ status: "deleted"; noteId: string } | { status: "conflict"; note: LeetcodeNote });
function errorText(cause: unknown) {
  const message = cause instanceof Error ? cause.message : "读取力扣笔记失败";
  return /No handler registered|leetcodeNotes is not a function/.test(message)
    ? "请重启桌面应用以启用笔记同步" : message;
}

// The parent keys the editor by account and problem; stale responses cannot reach a new editor.
export function useLeetcodeNotes(problemSlug: string, accountSlug?: string) {
  const [page, setPage] = useState<LeetcodeNotePage>();
  const [loading, setLoading] = useState(false);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState("");
  const alive = useRef(true), readBusy = useRef(false), writeBusy = useRef(false);
  const load = useCallback(async (offset = 0) => {
    if (!accountSlug || readBusy.current || writeBusy.current) return;
    const bridge = window.godeDesktop?.leetcodeNotes;
    if (!bridge) { setError("请在桌面应用中打开笔记"); return; }
    readBusy.current = true; setLoading(true); setError("");
    try {
      const result = await bridge("list", { accountSlug, problemSlug, offset });
      if (!alive.current || result.accountSlug !== accountSlug || result.problemSlug !== problemSlug) return;
      setPage(previous => ({ ...result, uncertainWrites: offset && previous
        ? [...new Set([...(previous.uncertainWrites ?? []), ...(result.uncertainWrites ?? [])])] : result.uncertainWrites, rows: offset && previous
        ? [...new Map([...previous.rows, ...result.rows].map(row => [row.id, row])).values()]
        : result.rows }));
      return result;
    } catch (cause) { if (alive.current) setError(errorText(cause)); }
    finally { readBusy.current = false; if (alive.current) setLoading(false); }
  }, [accountSlug, problemSlug]);
  useEffect(() => {
    alive.current = true;
    void load();
    return () => { alive.current = false; };
  }, [load]);
  useEffect(() => window.godeDesktop?.onLearningChanged(event => {
    if (event.kind === "notes" && event.owner === `leetcode:${accountSlug}` && event.problemSlug === problemSlug) void load();
  }), [accountSlug, problemSlug, load]);
  async function save(content: string, noteId?: string, baseVersion?: string) {
    if (!accountSlug || writeBusy.current || readBusy.current) return;
    const bridge = window.godeDesktop?.leetcodeNotes;
    if (!bridge) { setError("请重启桌面应用以启用笔记同步"); return; }
    writeBusy.current = true; setSaving(true); setError("");
    try {
      const result = await bridge("save", { accountSlug, problemSlug, content, noteId, baseVersion });
      if (!alive.current || result.accountSlug !== accountSlug || result.problemSlug !== problemSlug) return;
      setPage(previous => previous ? { ...previous,
        total: previous.total + (result.status === "saved" && !noteId && !result.recovered ? 1 : 0),
        nextOffset: previous.nextOffset + (result.status === "saved" && !noteId && !result.recovered ? 1 : 0),
        rows: [result.note, ...previous.rows.filter(row => row.id !== result.note.id)],
      } : { accountSlug, problemSlug, rows: [result.note], total: 1, nextOffset: 0, hasMore: false });
      return result;
    } catch (cause) {
      const message = errorText(cause);
      if (alive.current) {
        setError(message);
        return { status: "failed" as const, uncertain: /保存结果未确认|尚未确认|不一致/.test(message) };
      }
    } finally { writeBusy.current = false; if (alive.current) setSaving(false); }
  }
  async function acknowledge(noteId?: string) {
    if (!accountSlug || writeBusy.current || readBusy.current) return false;
    const bridge = window.godeDesktop?.leetcodeNotes;
    if (!bridge) return false;
    try {
      await bridge("acknowledge", { accountSlug, problemSlug, noteId });
      setPage(previous => previous ? { ...previous, uncertainWrites: previous.uncertainWrites?.filter(id => id !== (noteId || "new")) } : previous);
      setError(""); return true;
    } catch (cause) { if (alive.current) setError(errorText(cause)); return false; }
  }
  async function reconcile(content: string, noteId?: string, baseVersion?: string) {
    if (!accountSlug || writeBusy.current || readBusy.current) return;
    const bridge = window.godeDesktop?.leetcodeNotes;
    if (!bridge) return;
    writeBusy.current = true; setSaving(true);
    try {
      const result = await bridge("reconcile", { accountSlug, problemSlug, content, noteId, baseVersion });
      if (!alive.current || result.accountSlug !== accountSlug || result.problemSlug !== problemSlug) return;
      if (result.status === "saved") {
        setError("");
        setPage(previous => previous ? { ...previous, rows: [result.note, ...previous.rows.filter(note => note.id !== result.note.id)],
          uncertainWrites: previous.uncertainWrites?.filter(id => id !== (noteId || "new")) } : previous);
      }
      return result;
    } catch (cause) { if (alive.current) setError(errorText(cause)); }
    finally { writeBusy.current = false; if (alive.current) setSaving(false); }
  }
  async function remove(noteId: string, baseVersion: string) {
    if (!accountSlug || writeBusy.current || readBusy.current) return;
    const bridge = window.godeDesktop?.leetcodeNotes;
    if (!bridge) { setError("请重启桌面应用以启用笔记删除"); return; }
    writeBusy.current = true; setSaving(true); setError("");
    try {
      const result = await bridge("delete", { accountSlug, problemSlug, noteId, baseVersion });
      if (!alive.current || result.accountSlug !== accountSlug || result.problemSlug !== problemSlug) return;
      setPage(previous => {
        if (!previous) return previous;
        if (result.status === "conflict") return { ...previous, rows: previous.rows.map(note => note.id === noteId ? result.note : note) };
        const removed = previous.rows.some(note => note.id === noteId);
        return { ...previous, rows: previous.rows.filter(note => note.id !== noteId),
          total: Math.max(0, previous.total - (removed ? 1 : 0)),
          nextOffset: Math.max(0, previous.nextOffset - (removed ? 1 : 0)),
          uncertainWrites: previous.uncertainWrites?.filter(id => id !== noteId) };
      });
      return result;
    } catch (cause) {
      const message = errorText(cause);
      if (alive.current) {
        setError(message);
        return { status: "failed" as const, uncertain: /结果未确认|尚未确认/.test(message) };
      }
    } finally { writeBusy.current = false; if (alive.current) setSaving(false); }
  }
  return { page, loading, saving, error, load, save, remove, acknowledge, reconcile };
}
