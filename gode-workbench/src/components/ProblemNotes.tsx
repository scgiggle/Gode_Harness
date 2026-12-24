import { useEffect, useRef, useState } from "react";
import { CloudUpload, LoaderCircle, Plus } from "lucide-react";
import { readStored, writeStored } from "../lib/storage";
import { useLeetcodeNotes, type LeetcodeNote } from "../lib/useLeetcodeNotes";
import { NotesPicker, type NoteOption } from "./NotesPicker";

interface Draft {
  content: string;
  baseline?: string;
  baseVersion?: string;
  pending?: boolean;
  pendingContent?: string;
  conflict?: LeetcodeNote;
}
interface StoredDrafts { selected: string; drafts: Record<string, Draft> }
const NEW = "new";
const isNew = (id: string) => id === NEW || id.startsWith("draft:");
const backupId = () => `draft:${crypto.randomUUID()}`;

export function ProblemNotes({ problemSlug, accountSlug, onLogin }: {
  problemSlug: string; accountSlug?: string; onLogin: () => void;
}) {
  const storageKey = `notes.cloud-drafts.v1.${accountSlug ?? "anonymous"}.${problemSlug}`;
  const [state, setState] = useState<StoredDrafts>(() => {
    const stored = readStored<StoredDrafts | null>(storageKey, null);
    if (!stored || typeof stored.selected !== "string" || !stored.drafts || typeof stored.drafts !== "object")
      return { selected: NEW, drafts: {} };
    const drafts = { ...stored.drafts };
    let selected = stored.selected;
    // 只接续旧界面已经发起的云端保存；不再创建独立本地笔记。
    if (drafts.local?.pending) {
      const id = drafts[NEW] ? backupId() : NEW;
      drafts[id] = drafts.local;
      if (selected === "local") selected = id;
    }
    delete drafts.local;
    return { selected: selected === "local" ? NEW : selected, drafts };
  });
  const current = useRef(state), autoSelected = useRef(false);
  const [notice, setNotice] = useState("");
  const [storageError, setStorageError] = useState(false);
  const [deleting, setDeleting] = useState(false);
  const cloud = useLeetcodeNotes(problemSlug, accountSlug);
  function commit(next: StoredDrafts) {
    current.current = next; setState(next);
    setStorageError(!writeStored(storageKey, next));
  }
  const selected = state.selected;
  const selectedNote = cloud.page?.rows.find(row => row.id === selected);
  const draft = state.drafts[selected] ?? (selectedNote
    ? { content: selectedNote.content, baseline: selectedNote.content, baseVersion: selectedNote.version }
    : { content: "" });
  const blocked = !isNew(selected) && !draft.baseVersion;
  const pendingWrite = draft.pending || cloud.page?.uncertainWrites?.includes(isNew(selected) ? NEW : selected);

  useEffect(() => {
    if (!cloud.page) return;
    const next = { ...current.current, drafts: { ...current.current.drafts } };
    let changed = false;
    for (const note of cloud.page.rows) {
      const saved = next.drafts[note.id];
      if (saved && !saved.pending && !saved.conflict && saved.content === saved.baseline && saved.baseVersion !== note.version) {
        next.drafts[note.id] = { content: note.content, baseline: note.content, baseVersion: note.version }; changed = true;
      }
    }
    if (changed) commit(next);
    if (autoSelected.current) return;
    autoSelected.current = true;
    if (next.selected === NEW && !next.drafts[NEW]?.content && !next.drafts[NEW]?.pending && cloud.page.rows[0]) {
      const note = cloud.page.rows[0];
      commit({ selected: note.id, drafts: { ...next.drafts, [note.id]: { content: note.content, baseline: note.content, baseVersion: note.version } } });
    }
  }, [cloud.page]);

  function choose(id: string) {
    autoSelected.current = true;
    const note = cloud.page?.rows.find(row => row.id === id), drafts = { ...current.current.drafts };
    if (note && !drafts[id]) drafts[id] = { content: note.content, baseline: note.content, baseVersion: note.version };
    commit({ selected: id, drafts }); setNotice("");
  }
  function applySaved(choice: string, submitted: string, note: LeetcodeNote, fallback: Draft) {
    const latest = current.current.drafts[choice] ?? fallback, drafts = { ...current.current.drafts };
    if (isNew(choice)) delete drafts[choice];
    // 没有继续输入时使用云端实际正文；保存期间的新编辑继续保留。
    const content = latest.content === submitted ? note.content : latest.content;
    drafts[note.id] = { content, baseline: note.content, baseVersion: note.version };
    commit({ selected: current.current.selected === choice ? note.id : current.current.selected, drafts });
    setNotice(content === note.content ? "已保存到力扣" : "已保存，新增修改尚未同步");
  }
  async function save() {
    if (cloud.saving || cloud.loading || !accountSlug || blocked || draft.conflict || pendingWrite) return;
    const choice = selected, text = draft.content;
    const initial = { ...draft, pending: true, pendingContent: text };
    commit({ ...current.current, drafts: { ...current.current.drafts, [choice]: initial } }); setNotice("");
    const result = await cloud.save(text, isNew(choice) ? undefined : choice, draft.baseVersion);
    if (!result) return;
    const latest = current.current.drafts[choice] ?? initial;
    if (result.status === "failed") {
      commit({ ...current.current, drafts: { ...current.current.drafts, [choice]: { ...latest, pending: result.uncertain } } }); return;
    }
    if (result.status === "conflict") {
      commit({ ...current.current, drafts: { ...current.current.drafts, [choice]: { ...latest, pending: false, conflict: result.note } } }); return;
    }
    applySaved(choice, text, result.note, initial);
  }
  async function refresh() {
    const page = await cloud.load();
    if (!page) return;
    const choice = current.current.selected, saved = current.current.drafts[choice];
    if (!saved || (!saved.pending && !page?.uncertainWrites?.includes(isNew(choice) ? NEW : choice))) return;
    const text = saved.pendingContent ?? saved.content;
    const result = await cloud.reconcile(text, isNew(choice) ? undefined : choice, saved.baseVersion);
    if (result?.status === "saved") applySaved(choice, text, result.note, saved);
    else if (result?.status === "unresolved") setNotice("暂未核对成功，原稿已保留，请检查力扣原文。");
  }
  function useCloud() {
    if (!draft.conflict) return;
    const note = draft.conflict;
    commit({ selected, drafts: { ...current.current.drafts, [backupId()]: { content: draft.content },
      [selected]: { content: note.content, baseline: note.content, baseVersion: note.version } } });
    setNotice("已载入力扣版本，原内容保留为新笔记草稿");
  }
  async function remove(id: string) {
    if (cloud.loading || cloud.saving || deleting) return false;
    const saved = current.current.drafts[id];
    if (saved?.pending || cloud.page?.uncertainWrites?.includes(id)) { setNotice("请先刷新核对上次写入结果"); return false; }
    const note = cloud.page?.rows.find(row => row.id === id);
    setDeleting(true); setNotice("");
    try {
      if (note) {
        const result = await cloud.remove(id, saved?.baseVersion ?? note.version);
        if (!result || result.status === "failed") {
          if (result?.uncertain) commit({ ...current.current, drafts: { ...current.current.drafts,
            [id]: { ...(saved ?? { content: note.content, baseline: note.content, baseVersion: note.version }), pending: true } } });
          return false;
        }
        if (result.status === "conflict") {
          commit({ ...current.current, drafts: { ...current.current.drafts,
            [id]: { ...(saved ?? { content: note.content, baseline: note.content, baseVersion: note.version }), conflict: result.note } } });
          setNotice("力扣笔记已变化，未删除。请核对新版本。"); return false;
        }
      } else if (!saved || id === NEW) return false;
      const drafts = { ...current.current.drafts }; delete drafts[id]; autoSelected.current = true;
      commit({ selected: current.current.selected === id ? NEW : current.current.selected, drafts });
      setNotice(note ? "已从力扣删除笔记" : "草稿已删除");
      if (note) await cloud.load();
      return true;
    } finally { setDeleting(false); }
  }
  const extraIds = Object.keys(state.drafts).filter(id => id !== NEW && !cloud.page?.rows.some(row => row.id === id));
  const noteOptions: NoteOption[] = [
    { id: NEW, title: "新笔记" },
    ...(cloud.page?.rows.map(note => ({ id: note.id, title: (note.summary || note.content || "未命名笔记").replace(/\s+/g, " "),
      deleteKind: !state.drafts[note.id]?.pending && !cloud.page?.uncertainWrites?.includes(note.id) ? "cloud" as const : undefined })) ?? []),
    ...extraIds.map(id => ({ id, title: `${isNew(id) ? "新笔记草稿" : "未同步草稿"} · ${id.slice(-6)}`,
      deleteKind: !state.drafts[id]?.pending ? "draft" as const : undefined })),
  ];
  if (!accountSlug) return <div className="notes-pane"><div className="notes-status">登录后查看和编辑力扣笔记。<button onClick={onLogin}>登录力扣</button></div></div>;
  return <div className="notes-pane" aria-busy={cloud.loading || cloud.saving}>
    <div className="notes-toolbar">
      <NotesPicker options={noteOptions} selected={selected} disabled={cloud.saving || deleting}
        loading={cloud.loading} hasMore={!!cloud.page?.hasMore} error={cloud.error}
        onSelect={choose} onRefresh={() => void refresh()} onMore={() => void cloud.load(cloud.page?.nextOffset)} onDelete={remove} />
      <button className="icon-button" aria-label="新建笔记" data-tooltip="新建笔记" disabled={cloud.saving || deleting} onClick={() => choose(NEW)}><Plus size={15} /></button>
    </div>
    {cloud.error && <div className="notes-status notes-error" role="alert">{cloud.error}</div>}
    {storageError && <div className="notes-status notes-error" role="alert">草稿保存失败，请复制内容备份。</div>}
    {draft.conflict && <div className="notes-conflict" role="alert">力扣笔记已被修改，当前草稿已保留。
      <details><summary>查看力扣版本</summary><pre>{draft.conflict.content}</pre></details>
      <div><button onClick={useCloud}>使用力扣版本</button><button onClick={() => {
        const id = backupId(); commit({ selected: id, drafts: { ...current.current.drafts, [id]: { content: draft.content } } });
      }}>另存为新笔记</button></div>
    </div>}
    {pendingWrite && !cloud.saving && <div className="notes-status" role="alert">上次操作结果待核对，刷新后将尝试确认。
      <button disabled={cloud.loading} onClick={() => void refresh()}>刷新核对</button>
      <button disabled={cloud.loading} onClick={async () => {
        if (await cloud.acknowledge(isNew(selected) ? undefined : selected))
          commit({ ...current.current, drafts: { ...current.current.drafts, [selected]: { ...draft, pending: false, pendingContent: undefined } } });
      }}>已在力扣核对，继续编辑</button>
    </div>}
    <textarea aria-label="个人题目笔记" readOnly={deleting} placeholder={"## 解题思路\n\n## 易错点\n\n## 复杂度分析"} value={draft.content}
      onChange={event => { commit({ ...current.current, drafts: { ...current.current.drafts, [selected]: { ...draft, content: event.target.value } } }); setNotice(""); }} />
    <div className="notes-footer">
      <span role="status">{notice || (cloud.saving ? "正在核对或保存…" : draft.content !== draft.baseline ? "尚未保存到力扣" : "与力扣一致")}</span>
      <button className="notes-save" disabled={cloud.saving || cloud.loading || deleting || blocked || !!draft.conflict || !!pendingWrite || (!draft.content.trim() && isNew(selected))} onClick={() => void save()}>
        {cloud.saving ? <LoaderCircle size={14} className="notes-spin" /> : <CloudUpload size={14} />}保存到力扣
      </button>
    </div>
  </div>;
}
