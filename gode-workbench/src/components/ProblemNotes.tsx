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
  conflict?: LeetcodeNote;
}
interface StoredDrafts { selected: string; drafts: Record<string, Draft> }
const LOCAL = "local", NEW = "new";
const isNew = (id: string) => id === NEW || id.startsWith("draft:");
const backupId = () => `draft:${crypto.randomUUID()}`;
export function ProblemNotes({ problemSlug, accountSlug, localNote, onLocalNote, onLogin }: {
  problemSlug: string;
  accountSlug?: string;
  localNote: string;
  onLocalNote: (value: string) => void;
  onLogin: () => void;
}) {
  const storageKey = `notes.cloud-drafts.v1.${accountSlug ?? "anonymous"}.${problemSlug}`;
  const [state, setState] = useState<StoredDrafts>(() => {
    const stored = readStored<StoredDrafts | null>(storageKey, null);
    return stored && typeof stored.selected === "string" && stored.drafts && typeof stored.drafts === "object"
      ? stored : { selected: LOCAL, drafts: {} };
  });
  const current = useRef(state), local = useRef(localNote), autoSelected = useRef(false);
  local.current = localNote;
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
  const content = selected === LOCAL ? localNote : draft.content;
  const blocked = selected !== LOCAL && !isNew(selected) && !draft.baseVersion;
  const pendingWrite = draft.pending || cloud.page?.uncertainWrites?.includes(selected === LOCAL || isNew(selected) ? "new" : selected);
  useEffect(() => {
    if (!cloud.page) return;
    const next = { ...current.current, drafts: { ...current.current.drafts } };
    let changed = false;
    for (const note of cloud.page.rows) {
      const saved = next.drafts[note.id];
      if (saved && !saved.pending && !saved.conflict && saved.content === saved.baseline && saved.baseVersion !== note.version) {
        next.drafts[note.id] = { content: note.content, baseline: note.content, baseVersion: note.version };
        changed = true;
      }
    }
    if (changed) commit(next);
    if (autoSelected.current) return;
    autoSelected.current = true;
    if (current.current.selected === LOCAL && !local.current && !Object.keys(current.current.drafts).length && cloud.page.rows[0]) {
      const note = cloud.page.rows[0];
      commit({ selected: note.id, drafts: { [note.id]: { content: note.content, baseline: note.content, baseVersion: note.version } } });
    }
  }, [cloud.page]);
  function choose(id: string) {
    const note = cloud.page?.rows.find(row => row.id === id);
    const drafts = { ...current.current.drafts };
    if (note && !drafts[id]) drafts[id] = { content: note.content, baseline: note.content, baseVersion: note.version };
    commit({ selected: id, drafts }); setNotice("");
  }
  function edit(value: string) {
    if (selected === LOCAL) { onLocalNote(value); local.current = value; }
    else commit({ ...current.current, drafts: { ...current.current.drafts, [selected]: { ...draft, content: value } } });
    setNotice("");
  }
  async function save() {
    if (cloud.saving || cloud.loading || !accountSlug || blocked || draft.conflict || pendingWrite) return;
    const choice = selected, text = content, initial = { ...draft, content: text, pending: true };
    commit({ ...current.current, drafts: { ...current.current.drafts, [choice]: initial } });
    setNotice("");
    const result = await cloud.save(text, choice === LOCAL || isNew(choice) ? undefined : choice, draft.baseVersion);
    if (!result) return; // Unmounted: persisted pending draft is retained for verification next time.
    const latest = current.current.drafts[choice] ?? initial;
    if (result.status === "failed") {
      commit({ ...current.current, drafts: { ...current.current.drafts, [choice]: { ...latest, pending: result.uncertain } } });
      return;
    }
    if (result.status === "conflict") {
      commit({ ...current.current, drafts: { ...current.current.drafts, [choice]: { ...latest, pending: false, conflict: result.note } } });
      return;
    }
    const drafts = { ...current.current.drafts };
    if (isNew(choice) || choice === LOCAL) delete drafts[choice];
    const latestContent = choice === LOCAL ? local.current : latest.content;
    drafts[result.note.id] = { content: latestContent,
      baseline: result.note.content, baseVersion: result.note.version };
    commit({ selected: result.note.id, drafts });
    setNotice(latestContent === result.note.content ? "已保存到力扣" : "已保存，新增修改仍在本地");
  }
  function useCloud() {
    if (!draft.conflict) return;
    // Keep the displaced text as a separate new-note draft.
    const note = draft.conflict;
    commit({ selected, drafts: { ...current.current.drafts,
      [backupId()]: { content: draft.content },
      [selected]: { content: note.content, baseline: note.content, baseVersion: note.version } } });
    setNotice("已载入云端版本，原草稿保留在笔记列表中");
  }
  async function remove(id: string) {
    if (cloud.loading || cloud.saving || deleting) return false;
    const saved = current.current.drafts[id];
    if (saved?.pending || cloud.page?.uncertainWrites?.includes(id)) {
      setNotice("请先核对上次写入结果，再删除笔记"); return false;
    }
    const note = cloud.page?.rows.find(row => row.id === id);
    setDeleting(true); setNotice("");
    try {
      if (note) {
        const result = await cloud.remove(id, saved?.baseVersion ?? note.version);
        if (!result) return false;
        if (result.status === "failed") {
          if (result.uncertain) commit({ ...current.current, drafts: { ...current.current.drafts,
            [id]: { ...(saved ?? { content: note.content, baseline: note.content, baseVersion: note.version }), pending: true } } });
          return false;
        }
        if (result.status === "conflict") {
          commit({ ...current.current, drafts: { ...current.current.drafts,
            [id]: { ...(saved ?? { content: note.content, baseline: note.content, baseVersion: note.version }), conflict: result.note } } });
          setNotice("云端笔记已变化，未删除。请打开笔记核对新版本后再操作。"); return false;
        }
      } else if (id === LOCAL) {
        onLocalNote(""); local.current = "";
      } else if (!saved || id === NEW) return false;
      const drafts = { ...current.current.drafts }; delete drafts[id];
      autoSelected.current = true;
      commit({ selected: current.current.selected === id ? LOCAL : current.current.selected, drafts });
      setNotice(note ? "已从力扣删除笔记" : id === LOCAL ? "本地笔记已清空" : "本地草稿已删除");
      // 删除改变分页偏移，回到第一页核对；其他笔记的未提交草稿继续保留。
      if (note) await cloud.load();
      return true;
    } finally { setDeleting(false); }
  }
  const extraIds = Object.keys(state.drafts).filter(id => id !== LOCAL && id !== NEW && !cloud.page?.rows.some(row => row.id === id));
  const noteOptions: NoteOption[] = [
    { id: LOCAL, title: "本地笔记", deleteKind: localNote && !state.drafts[LOCAL]?.pending ? "local" : undefined },
    ...(accountSlug ? [{ id: NEW, title: "新笔记" }] : []),
    ...(cloud.page?.rows.map(note => ({ id: note.id, title: (note.summary || note.content || "未命名笔记").replace(/\s+/g, " "),
      deleteKind: !state.drafts[note.id]?.pending && !cloud.page?.uncertainWrites?.includes(note.id) ? "cloud" as const : undefined })) ?? []),
    ...extraIds.map(id => ({ id, title: `${isNew(id) ? "新笔记草稿" : "云端草稿"} · ${id.slice(-6)}`,
      deleteKind: !state.drafts[id]?.pending ? "draft" as const : undefined })),
  ];
  return <div className="notes-pane" aria-busy={cloud.loading || cloud.saving}>
    <div className="notes-toolbar">
      <NotesPicker options={noteOptions} selected={selected} disabled={cloud.saving}
        loading={cloud.loading} hasMore={!!cloud.page?.hasMore} error={cloud.error}
        onSelect={choose} onRefresh={() => void cloud.load()} onMore={() => void cloud.load(cloud.page?.nextOffset)} onDelete={remove} />
      {accountSlug && <>
        <button className="icon-button" aria-label="新建笔记" data-tooltip="新建笔记" disabled={cloud.saving} onClick={() => choose(NEW)}><Plus size={15} /></button>
      </>}
    </div>
    {!accountSlug && <div className="notes-status">本地笔记自动保留。<button onClick={onLogin}>登录力扣以同步</button></div>}
    {cloud.error && <div className="notes-status notes-error" role="alert">{cloud.error}</div>}
    {storageError && <div className="notes-status notes-error" role="alert">本地草稿保存失败，请复制内容备份后再关闭。</div>}
    {draft.conflict && <div className="notes-conflict" role="alert">
      云端笔记已被修改，当前草稿已保留。
      <details><summary>查看云端版本</summary><pre>{draft.conflict.content}</pre></details>
      <div><button onClick={useCloud}>使用云端版本</button><button onClick={() => {
        const id = backupId();
        commit({ selected: id, drafts: { ...current.current.drafts, [id]: { content } } });
      }}>将草稿另存为新笔记</button></div>
    </div>}
    {pendingWrite && !cloud.saving && <div className="notes-status" role="alert">上次保存或删除结果尚未核对。请刷新列表并检查力扣原文，避免重复操作。
      <button disabled={cloud.loading} onClick={async () => {
        if (await cloud.acknowledge(selected === LOCAL || isNew(selected) ? undefined : selected))
          commit({ ...current.current, drafts: { ...current.current.drafts, [selected]: { ...draft, pending: false } } });
      }}>已核对，继续编辑</button>
    </div>}
    <textarea aria-label="个人题目笔记" readOnly={deleting} placeholder={"## 解题思路\n\n## 易错点\n\n## 复杂度分析"} value={content} onChange={event => edit(event.target.value)} />
    <div className="notes-footer">
      <span role="status">{notice || (cloud.saving ? "正在保存…" : selected === LOCAL ? "仅保存在本地" : content !== draft.baseline ? "草稿保存在本地" : !selectedNote || cloud.error ? "本地副本" : "与力扣一致")}</span>
      {accountSlug && <button className="notes-save" disabled={cloud.saving || cloud.loading || blocked || !!draft.conflict || !!pendingWrite || (!content.trim() && (selected === LOCAL || isNew(selected)))} onClick={() => void save()}>
        {cloud.saving ? <LoaderCircle size={14} className="notes-spin" /> : <CloudUpload size={14} />}保存到力扣
      </button>}
    </div>
  </div>;
}
