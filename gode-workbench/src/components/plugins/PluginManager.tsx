import { useEffect, useRef, useState, type RefObject } from "react";
import {
  ChevronDown,
  ChevronRight,
  Power,
  RefreshCw,
  Search,
  Trash2,
} from "lucide-react";
import { PluginArtwork } from "./PluginArtwork";
import { PluginIcon } from "./PluginIcon";
import { PluginActions } from "./PluginActions";
import { useWorkbenchPlugins } from "../../lib/plugins/WorkbenchPluginProvider";
import { isPluginView } from "../../lib/plugins/usePluginViews";

export function PluginManager({
  onClose,
  triggerRef,
  variant = "popover",
}:
  | {
      variant?: "popover";
      onClose: () => void;
      triggerRef: RefObject<HTMLButtonElement | null>;
    }
  | { variant: "sidebar"; onClose?: never; triggerRef?: never }) {
  const { plugins, error, refresh, change, openPlugin } = useWorkbenchPlugins();
  const library = variant === "sidebar";
  const deleteLabel = library ? "删除" : "卸载";
  const root = useRef<HTMLElement>(null);
  const [busy, setBusy] = useState("");
  const [failure, setFailure] = useState("");
  const [confirm, setConfirm] = useState("");
  const [query, setQuery] = useState("");
  const [collapsed, setCollapsed] = useState(false);
  const search = query.trim().toLocaleLowerCase();
  const visiblePlugins = plugins.filter((p) =>
    `${p.title} ${p.description} ${p.id}`.toLocaleLowerCase().includes(search),
  );
  useEffect(() => {
    if (library) return;
    const outside = (e: PointerEvent) => {
      if (
        !root.current?.contains(e.target as Node) &&
        !triggerRef?.current?.contains(e.target as Node)
      )
        onClose?.();
    };
    const escape = (e: KeyboardEvent) => {
      if (e.key === "Escape") {
        e.preventDefault();
        onClose?.();
        triggerRef?.current?.focus();
      }
    };
    document.addEventListener("pointerdown", outside);
    document.addEventListener("keydown", escape);
    return () => {
      document.removeEventListener("pointerdown", outside);
      document.removeEventListener("keydown", escape);
    };
  }, [library, onClose, triggerRef]);
  async function run(action: "enable" | "disable" | "remove", id: string) {
    if (busy) return;
    setBusy(id);
    setFailure("");
    try {
      await change(action, id);
      setConfirm("");
    } catch (e) {
      setFailure(e instanceof Error ? e.message : "插件操作失败");
    } finally {
      setBusy("");
    }
  }
  return (
    <section
      ref={root}
      className={
        library ? "plugin-library" : "chat-history-popover plugin-manager"
      }
      aria-label={library ? "插件库" : "界面插件"}
    >
      <div className={`plugin-manager-heading ${library ? "sidebar-panel-heading" : ""}`}>
        <span className="sidebar-panel-title"><PluginIcon size={15} /><strong>{library ? "插件库" : "界面插件"}</strong></span>
        <button
          className="icon-button"
          aria-label="刷新插件"
          disabled={Boolean(busy) || !window.godeDesktop?.plugins}
          onClick={() => void refresh()}
        >
          <RefreshCw size={14} />
        </button>
      </div>
      {library && (
        <label className="explorer-search plugin-library-search">
          <Search size={14} aria-hidden="true" />
          <input
            aria-label="搜索已安装插件"
            placeholder="搜索已安装插件…"
            value={query}
            onChange={(event) => setQuery(event.target.value)}
          />
        </label>
      )}
      {library && (
        <button
          className="plugin-library-group"
          aria-expanded={!collapsed}
          onClick={() => setCollapsed(!collapsed)}
        >
          {collapsed ? <ChevronRight size={14} /> : <ChevronDown size={14} />}
          <span>已安装</span>
          <span className="plugin-library-count">{visiblePlugins.length}</span>
        </button>
      )}
      <div className="plugin-manager-list" hidden={library && collapsed}>
        {visiblePlugins.map((p) => (
          <div
            className="plugin-manager-item"
            key={p.id}
            data-plugin-id={p.id}
            data-enabled={p.enabled}
          >
            {library && <PluginArtwork icon={p.icon} enabled={p.enabled} />}
            <div className="plugin-manager-meta">
              <strong title={p.title}>
                {p.enabled && isPluginView(p) ? (
                  <button
                    className="plugin-library-open"
                    aria-label={`打开插件：${p.title}`}
                    onClick={() => {
                      openPlugin(p.id);
                      onClose?.();
                    }}
                  >
                    {p.title}
                  </button>
                ) : (
                  p.title
                )}
              </strong>
              {library && p.description && (
                <p title={p.description}>{p.description}</p>
              )}
              <div
                className={
                  library ? "plugin-library-footer" : "plugin-manager-status"
                }
              >
                <span
                  className={
                    library
                      ? `plugin-library-status library-item-status status-${p.enabled ? p.runtime.status : "disabled"}`
                      : undefined
                  }
                >
                  {p.enabled
                    ? p.runtime.status === "active"
                      ? "运行中"
                      : p.runtime.status === "failed"
                        ? "启动失败"
                        : "等待显示"
                    : "已停用"}
                </span>
                {library && (
                  <PluginActions
                    title={p.title}
                    enabled={p.enabled}
                    disabled={Boolean(busy)}
                    onToggle={() =>
                      void run(p.enabled ? "disable" : "enable", p.id)
                    }
                    onRemove={() => setConfirm(p.id)}
                  />
                )}
              </div>
              {!library && p.description && <p>{p.description}</p>}
              {p.runtime.error && (
                <p className="workbench-plugin-error">{p.runtime.error}</p>
              )}
            </div>
            {!library && (
              <>
                <button
                  className="icon-button"
                  aria-label={`${p.enabled ? "停用" : "启用"}插件：${p.title}`}
                  data-tooltip={p.enabled ? "停用" : "启用"}
                  disabled={Boolean(busy)}
                  onClick={() =>
                    void run(p.enabled ? "disable" : "enable", p.id)
                  }
                >
                  <Power size={14} />
                </button>
                <button
                  className="icon-button"
                  aria-label={`${deleteLabel}插件：${p.title}`}
                  data-tooltip={deleteLabel}
                  disabled={Boolean(busy)}
                  onClick={() => setConfirm(p.id)}
                >
                  <Trash2 size={14} />
                </button>
              </>
            )}
          </div>
        ))}
        {!visiblePlugins.length && !error && (
          <p className="chat-history-empty">
            {search
              ? "没有匹配的插件"
              : library
                ? "暂无已安装插件"
                : "在对话中描述你想创建的小组件。"}
          </p>
        )}
      </div>
      {confirm && (
        <div
          className="chat-history-confirm"
          role="group"
          aria-label={`确认${deleteLabel}插件`}
        >
          <p>
            {deleteLabel}“
            {plugins.find((p) => p.id === confirm)?.title || confirm}”？
          </p>
          <div>
            <button disabled={Boolean(busy)} onClick={() => setConfirm("")}>
              取消
            </button>
            <button
              disabled={Boolean(busy)}
              onClick={() => void run("remove", confirm)}
            >
              {deleteLabel}
            </button>
          </div>
        </div>
      )}
      {(failure || error) && (
        <p className="workbench-plugin-error" role="alert">
          {failure || error}
        </p>
      )}
    </section>
  );
}
