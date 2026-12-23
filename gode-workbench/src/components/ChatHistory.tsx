import { useCallback, useEffect, useRef, useState } from "react";
import type { RefObject } from "react";
import { Check, RefreshCw, Search, Trash2 } from "lucide-react";
import type { LoopChatSummary } from "../lib/useLoopChat";

const dateFormat = new Intl.DateTimeFormat("zh-CN", {
  year: "numeric",
  month: "numeric",
  day: "numeric",
  hour: "2-digit",
  minute: "2-digit",
});

function relativeTime(time: string) {
  const minutes = Math.max(
    0,
    Math.floor((Date.now() - Date.parse(time)) / 60000),
  );
  if (minutes < 1) return "刚刚";
  if (minutes < 60) return `${minutes}m`;
  const hours = Math.floor(minutes / 60);
  if (hours < 24) return `${hours}h`;
  const days = Math.floor(hours / 24);
  if (days < 7) return `${days}d`;
  if (days < 30) return `${Math.floor(days / 7)}w`;
  if (days < 365) return `${Math.floor(days / 30)}mo`;
  return `${Math.floor(days / 365)}y`;
}

export function ChatHistory({
  currentSessionId,
  busy,
  onSelect,
  onDelete,
  onClose,
  triggerRef,
}: {
  currentSessionId: string;
  busy: boolean;
  onSelect: (id: string) => Promise<boolean>;
  onDelete: (id: string) => Promise<boolean>;
  onClose: () => void;
  triggerRef: RefObject<HTMLButtonElement | null>;
}) {
  const [sessions, setSessions] = useState<LoopChatSummary[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState("");
  const [hasMore, setHasMore] = useState(false);
  const [nextOffset, setNextOffset] = useState(0);
  const [selecting, setSelecting] = useState("");
  const [confirmDelete, setConfirmDelete] = useState<LoopChatSummary | null>(
    null,
  );
  const [removing, setRemoving] = useState(false);
  const [query, setQuery] = useState("");
  const epoch = useRef(0);
  const root = useRef<HTMLElement>(null);
  const input = useRef<HTMLInputElement>(null);
  const search = query.trim().toLocaleLowerCase();
  const visibleSessions = sessions.filter((session) =>
    session.title.toLocaleLowerCase().includes(search),
  );

  const load = useCallback(async (offset = 0) => {
    const version = ++epoch.current;
    setLoading(true);
    setError("");
    try {
      const bridge = window.godeDesktop?.chat;
      if (!bridge) throw new Error("请在桌面应用中查看历史会话");
      const result = await bridge("history", { offset });
      if (version !== epoch.current) return;
      setSessions((old) =>
        offset === 0
          ? result.sessions
          : [
              ...new Map(
                [...old, ...result.sessions].map((session) => [
                  session.sessionId,
                  session,
                ]),
              ).values(),
            ],
      );
      setHasMore(result.hasMore);
      setNextOffset(result.nextOffset);
    } catch {
      if (version === epoch.current)
        setError("历史会话读取失败，请确认新版后端已启动后重试。");
    } finally {
      if (version === epoch.current) setLoading(false);
    }
  }, []);

  useEffect(() => {
    void load();
    input.current?.focus({ preventScroll: true });
    return () => {
      epoch.current++;
    };
  }, [load]);

  useEffect(() => {
    function outside(event: PointerEvent) {
      if (
        !root.current?.contains(event.target as Node) &&
        !triggerRef.current?.contains(event.target as Node)
      )
        onClose();
    }
    function escape(event: KeyboardEvent) {
      if (event.key !== "Escape") return;
      event.preventDefault();
      event.stopPropagation();
      onClose();
      triggerRef.current?.focus({ preventScroll: true });
    }
    document.addEventListener("pointerdown", outside);
    document.addEventListener("keydown", escape, true);
    return () => {
      document.removeEventListener("pointerdown", outside);
      document.removeEventListener("keydown", escape, true);
    };
  }, [onClose, triggerRef]);

  // Searching progressively includes older pages rather than only the first 50 sessions.
  useEffect(() => {
    if (!search || !hasMore || loading || error || selecting || removing)
      return;
    const timer = setTimeout(() => void load(nextOffset), 200);
    return () => clearTimeout(timer);
  }, [search, hasMore, loading, error, selecting, removing, nextOffset, load]);

  async function select(id: string) {
    if (busy || selecting || removing) return;
    setSelecting(id);
    setError("");
    try {
      if (await onSelect(id)) {
        onClose();
        triggerRef.current?.focus({ preventScroll: true });
      } else setError("会话打开失败，请检查后端连接后重试。");
    } finally {
      setSelecting("");
    }
  }

  async function remove() {
    if (!confirmDelete || busy || selecting || removing || loading) return;
    setRemoving(true);
    setError("");
    try {
      if (await onDelete(confirmDelete.sessionId)) {
        input.current?.focus({ preventScroll: true });
        setConfirmDelete(null);
        // 删除会改变分页偏移，从第一页重新读取，避免跳过尚未加载的会话。
        await load();
      } else setError("删除失败，请检查后端连接并重试。");
    } finally {
      setRemoving(false);
    }
  }

  return (
    <section
      ref={root}
      id="chat-history"
      className="chat-history-popover"
      aria-label="历史会话"
      onBlur={(event) => {
        const next = event.relatedTarget as Node | null;
        if (
          next &&
          !event.currentTarget.contains(next) &&
          !triggerRef.current?.contains(next)
        )
          onClose();
      }}
      onKeyDown={(event) => {
        if (event.key !== "ArrowDown" && event.key !== "ArrowUp") return;
        const rows = Array.from(
          root.current?.querySelectorAll<HTMLButtonElement>(
            ".chat-history-item:not(:disabled)",
          ) || [],
        );
        if (!rows.length) return;
        event.preventDefault();
        const index = rows.indexOf(document.activeElement as HTMLButtonElement);
        const next =
          index < 0
            ? event.key === "ArrowDown"
              ? 0
              : rows.length - 1
            : (index + (event.key === "ArrowDown" ? 1 : -1) + rows.length) %
              rows.length;
        rows[next].focus({ preventScroll: true });
        rows[next].scrollIntoView({ block: "nearest" });
      }}
    >
      <div className="chat-history-search">
        <Search size={14} aria-hidden="true" />
        <input
          ref={input}
          aria-label="搜索历史会话"
          placeholder="搜索最近会话…"
          value={query}
          onChange={(event) => setQuery(event.target.value)}
        />
        <button
          className="icon-button"
          aria-label="刷新历史会话"
          data-tooltip="刷新历史会话"
          disabled={loading || Boolean(selecting) || removing}
          onClick={() => void load()}
        >
          <RefreshCw
            size={14}
            className={loading ? "history-refreshing" : undefined}
          />
        </button>
      </div>
      <div className="chat-history-list" aria-busy={loading}>
        {visibleSessions.map((session) => {
          const current = session.sessionId === currentSessionId;
          return (
            <div className="chat-history-row" key={session.sessionId}>
              <button
                data-session-id={session.sessionId}
                className={`chat-history-item ${current ? "current" : ""}`}
                aria-label={`打开会话：${session.title}`}
                aria-current={current ? "true" : undefined}
                data-tooltip={session.title}
                disabled={
                  busy || Boolean(selecting) || removing || !session.available
                }
                onClick={() => void select(session.sessionId)}
              >
                <span className="chat-history-title">{session.title}</span>
                {current && (
                  <Check
                    size={14}
                    className="chat-history-current"
                    aria-label="当前会话"
                  />
                )}
                <time
                  className="chat-history-time"
                  dateTime={session.updatedAt}
                  aria-label={dateFormat.format(new Date(session.updatedAt))}
                >
                  {relativeTime(session.updatedAt)}
                </time>
              </button>
              <button
                className="icon-button chat-history-delete"
                aria-label={`删除会话：${session.title}`}
                data-tooltip="删除对话"
                disabled={busy || loading || Boolean(selecting) || removing}
                onClick={() => setConfirmDelete(session)}
              >
                <Trash2 size={14} />
              </button>
            </div>
          );
        })}
        {!loading && !hasMore && !error && visibleSessions.length === 0 && (
          <p className="chat-history-empty">
            {search ? "没有匹配的会话" : "还没有历史会话"}
          </p>
        )}
      </div>
      {confirmDelete && (
        <div
          className="chat-history-confirm"
          role="group"
          aria-label="确认删除对话"
        >
          <p>删除“{confirmDelete.title}”？聊天记录无法恢复。</p>
          <div>
            <button disabled={removing} onClick={() => setConfirmDelete(null)}>
              取消
            </button>
            <button
              className="chat-history-confirm-delete"
              disabled={busy || loading || removing || Boolean(selecting)}
              onClick={() => void remove()}
            >
              {removing ? "正在删除…" : "删除"}
            </button>
          </div>
        </div>
      )}
      {busy && <p className="chat-notice">当前回复结束后可切换会话。</p>}
      {loading && (
        <p className="chat-notice" role="status">
          正在读取历史会话…
        </p>
      )}
      {error && (
        <p className="chat-history-error" role="alert">
          {error}
          <button disabled={loading || removing} onClick={() => void load()}>
            重试
          </button>
        </p>
      )}
      {hasMore && (
        <button
          className="chat-history-more"
          disabled={loading || Boolean(selecting) || removing}
          onClick={() => void load(nextOffset)}
        >
          加载更多
        </button>
      )}
    </section>
  );
}
