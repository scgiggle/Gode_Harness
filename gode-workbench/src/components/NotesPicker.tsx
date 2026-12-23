import { useEffect, useId, useRef, useState } from "react";
import { Check, ChevronDown, RefreshCw, Search, Trash2 } from "lucide-react";

export interface NoteOption { id: string; title: string; deleteKind?: "cloud" | "local" | "draft" }

export function NotesPicker({ options, selected, disabled, loading, hasMore, error, onSelect, onRefresh, onMore, onDelete }: {
  options: NoteOption[];
  selected: string;
  disabled: boolean;
  loading: boolean;
  hasMore: boolean;
  error: string;
  onSelect: (id: string) => void;
  onRefresh: () => void;
  onMore: () => void;
  onDelete: (id: string) => Promise<boolean>;
}) {
  const [open, setOpen] = useState(false);
  const [query, setQuery] = useState("");
  const [confirmDelete, setConfirmDelete] = useState<NoteOption | null>(null);
  const [removing, setRemoving] = useState(false);
  const removeBusy = useRef(false);
  const trigger = useRef<HTMLButtonElement>(null);
  const panel = useRef<HTMLElement>(null);
  const input = useRef<HTMLInputElement>(null);
  const id = useId();
  const title = options.find(option => option.id === selected)?.title ?? "选择笔记";
  const visible = options.filter(option => option.title.toLocaleLowerCase().includes(query.trim().toLocaleLowerCase()));
  function close(restoreFocus = false) {
    setOpen(false);
    if (restoreFocus) trigger.current?.focus({ preventScroll: true });
  }
  useEffect(() => {
    if (!open) return;
    input.current?.focus({ preventScroll: true });
    function outside(event: PointerEvent) {
      if (!panel.current?.contains(event.target as Node) && !trigger.current?.contains(event.target as Node)) setOpen(false);
    }
    function escape(event: KeyboardEvent) {
      if (event.key !== "Escape") return;
      event.preventDefault(); event.stopPropagation();
      setOpen(false); trigger.current?.focus({ preventScroll: true });
    }
    document.addEventListener("pointerdown", outside);
    document.addEventListener("keydown", escape, true);
    return () => {
      document.removeEventListener("pointerdown", outside);
      document.removeEventListener("keydown", escape, true);
    };
  }, [open]);
  useEffect(() => { if (disabled && !removing) setOpen(false); }, [disabled, removing]);
  useEffect(() => { if (!open) setConfirmDelete(null); }, [open]);
  async function remove() {
    if (!confirmDelete || disabled || loading || removeBusy.current) return;
    removeBusy.current = true; setRemoving(true);
    try {
      if (await onDelete(confirmDelete.id)) {
        setConfirmDelete(null);
        input.current?.focus({ preventScroll: true });
      }
    } finally { removeBusy.current = false; setRemoving(false); }
  }
  return <div className="notes-picker" onBlur={event => {
    const next = event.relatedTarget as Node | null;
    if (next && !event.currentTarget.contains(next)) close();
  }}>
    <button ref={trigger} className="notes-picker-trigger" aria-label={`选择笔记：${title}`}
      aria-haspopup="dialog" aria-expanded={open} aria-controls={open ? id : undefined} disabled={disabled || removing}
      onClick={() => { setQuery(""); setOpen(value => !value); }}
      onKeyDown={event => {
        if (event.key === "ArrowDown" || event.key === "ArrowUp") {
          event.preventDefault(); setQuery(""); setOpen(true);
        }
      }}>
      <span>{title}</span><ChevronDown size={14} aria-hidden="true" />
    </button>
    {open && <section ref={panel} id={id} role="dialog" aria-label="笔记列表"
      className="chat-history-popover notes-picker-popover"
      onKeyDown={event => {
        if (!["ArrowDown", "ArrowUp"].includes(event.key)) return;
        const rows = Array.from(panel.current?.querySelectorAll<HTMLButtonElement>(".chat-history-item:not(:disabled)") ?? []);
        if (!rows.length) return;
        event.preventDefault();
        const index = rows.indexOf(document.activeElement as HTMLButtonElement);
        const next = index < 0 ? (event.key === "ArrowDown" ? 0 : rows.length - 1)
          : (index + (event.key === "ArrowDown" ? 1 : -1) + rows.length) % rows.length;
        rows[next].focus({ preventScroll: true }); rows[next].scrollIntoView({ block: "nearest" });
      }}>
      <div className="chat-history-search">
        <Search size={14} aria-hidden="true" />
        <input ref={input} aria-label="搜索笔记" placeholder="搜索笔记…" value={query} onChange={event => setQuery(event.target.value)} />
        <button className="icon-button" aria-label="刷新笔记" data-tooltip="刷新笔记" disabled={loading || disabled || removing} onClick={() => { setConfirmDelete(null); onRefresh(); }}>
          <RefreshCw size={14} className={loading ? "notes-spin" : undefined} />
        </button>
      </div>
      <div className="chat-history-list" aria-busy={loading}>
        {visible.map(option => <div className="chat-history-row" key={option.id}>
          <button className={`chat-history-item ${option.id === selected ? "current" : ""}`}
            data-note-id={option.id} aria-label={`打开笔记：${option.title}`} aria-current={option.id === selected ? "true" : undefined}
            data-tooltip={option.title} disabled={disabled || removing} onClick={() => { onSelect(option.id); close(true); }}>
            <span className="chat-history-title">{option.title}</span>
            {option.id === selected && <Check size={14} className="chat-history-current" aria-label="当前笔记" />}
          </button>
          {option.deleteKind && <button className="icon-button chat-history-delete"
            aria-label={`删除笔记：${option.title}`} data-tooltip="删除笔记" disabled={disabled || loading || removing}
            onClick={() => setConfirmDelete(option)}><Trash2 size={14} /></button>}
        </div>)}
        {!visible.length && <p className="chat-history-empty">没有匹配的笔记</p>}
      </div>
      {confirmDelete && <div className="chat-history-confirm" role="group" aria-label="确认删除笔记">
        <p>{confirmDelete.deleteKind === "cloud" ? `删除“${confirmDelete.title}”？力扣笔记及其本地草稿都会删除，无法恢复。`
          : confirmDelete.deleteKind === "local" ? "清空本地笔记？此操作无法恢复，不影响力扣笔记。"
          : `删除“${confirmDelete.title}”？只删除本地草稿，不影响力扣笔记。`}</p>
        <div><button disabled={removing} onClick={() => setConfirmDelete(null)}>取消</button>
          <button className="chat-history-confirm-delete" disabled={disabled || loading || removing} onClick={() => void remove()}>
            {removing ? "正在删除…" : "删除"}
          </button></div>
      </div>}
      {loading && <p className="notes-picker-notice" role="status">正在读取笔记…</p>}
      {error && <p className="notes-picker-notice notes-error" role="alert">{error}</p>}
      {hasMore && <button className="chat-history-more" disabled={loading || disabled || removing} onClick={onMore}>加载更多笔记</button>}
    </section>}
  </div>;
}
