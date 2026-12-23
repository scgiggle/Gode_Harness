import { useEffect, useRef } from "react";
import { BookOpen, FileCode2, Plus, X } from "lucide-react";
import { useWorkbenchPlugins } from "../../lib/plugins/WorkbenchPluginProvider";
import { PluginArtwork } from "./PluginArtwork";
import { PluginFrame } from "./PluginFrame";

export function PluginEditorTabs({
  fileName,
  problemLabel,
  onSearch,
  readingTab,
  onSelectTab,
}: {
  fileName: string;
  problemLabel: string;
  onSearch: () => void;
  readingTab?: { title: string; active: boolean; onActivate: () => void; onClose: () => void };
  onSelectTab?: () => void;
}) {
  const {
    plugins,
    openPluginIds,
    activeEditorTab,
    openPlugin,
    closePlugin,
    activateCode,
  } = useWorkbenchPlugins();
  const strip = useRef<HTMLDivElement>(null);
  const tabs = openPluginIds.flatMap((id) =>
    plugins.filter((p) => p.id === id && p.enabled && p.slot === "editor.tab"),
  );
  useEffect(() => {
    strip.current
      ?.querySelector('[aria-selected="true"]')
      ?.scrollIntoView({ block: "nearest", inline: "nearest" });
  }, [activeEditorTab, readingTab?.active, readingTab?.title]);

  return (
    <div className="workspace-tabs">
      <div
        className="workspace-tab-strip"
        ref={strip}
        role="tablist"
        aria-label="编辑区标签页"
        onKeyDown={(event) => {
          if (!["ArrowLeft", "ArrowRight", "Home", "End"].includes(event.key))
            return;
          if (
            !(event.target instanceof HTMLElement) ||
            event.target.getAttribute("role") !== "tab"
          )
            return;
          event.preventDefault();
          const elements = Array.from(
            strip.current!.querySelectorAll<HTMLButtonElement>('[role="tab"]'),
          );
          const index = elements.indexOf(event.target as HTMLButtonElement);
          const next =
            event.key === "Home"
              ? 0
              : event.key === "End"
                ? elements.length - 1
                : (index +
                    (event.key === "ArrowRight" ? 1 : -1) +
                    elements.length) %
                  elements.length;
          elements[next]?.click();
          elements[next]?.focus();
        }}
      >
        <button
          className={`workspace-tab ${activeEditorTab === "code" && !readingTab?.active ? "active" : ""}`}
          role="tab"
          id="workbench-code-tab"
          aria-controls="workbench-code-panel"
          aria-selected={activeEditorTab === "code" && !readingTab?.active}
          tabIndex={activeEditorTab === "code" && !readingTab?.active ? 0 : -1}
          onClick={() => { onSelectTab?.(); activateCode(); }}
        >
          <FileCode2 size={14} />
          <span>{fileName}</span>
          {problemLabel && <span className="tab-dot" />}
        </button>
        {readingTab && <div className={`workspace-tab plugin-workspace-tab${readingTab.active ? " active" : ""}`}>
          <button className="plugin-tab-select" role="tab" id="workbench-solution-tab"
            aria-controls="workbench-solution-panel" aria-selected={readingTab.active}
            tabIndex={readingTab.active ? 0 : -1} onClick={readingTab.onActivate}>
            <BookOpen size={14} /><span>{readingTab.title}</span>
          </button>
          <button className="icon-button plugin-tab-close" aria-label="关闭题解" data-tooltip="关闭题解" onClick={readingTab.onClose}><X size={12} /></button>
        </div>}
        {tabs.map((plugin) => (
          <div
            key={plugin.id}
            className={`workspace-tab plugin-workspace-tab ${activeEditorTab === plugin.id ? "active" : ""}`}
          >
            <button
              className="plugin-tab-select"
              role="tab"
              id={`plugin-tab-${plugin.id}`}
              aria-controls={`plugin-panel-${plugin.id}`}
              aria-selected={activeEditorTab === plugin.id}
              tabIndex={activeEditorTab === plugin.id ? 0 : -1}
              onClick={() => { onSelectTab?.(); openPlugin(plugin.id); }}
            >
              <PluginArtwork icon={plugin.icon} enabled />
              <span>{plugin.title}</span>
            </button>
            <button
              className="icon-button plugin-tab-close"
              aria-label={`关闭标签页：${plugin.title}`}
              data-tooltip="关闭标签页"
              onClick={() => void closePlugin(plugin.id)}
            >
              <X size={12} />
            </button>
          </div>
        ))}
      </div>
      <button
        className="icon-button"
        data-tooltip="搜索并切换题目"
        aria-label="搜索并切换题目"
        onClick={onSearch}
      >
        <Plus size={16} />
      </button>
      <div className="tabs-spacer" />
      {problemLabel && <span className="workspace-local">
        <span />
        {problemLabel}
      </span>}
    </div>
  );
}

/** 已打开的页保持挂载，切换标签不会丢失插件状态或重复启动脚本。 */
export function PluginEditorPanels() {
  const { plugins, openPluginIds, activeEditorTab } = useWorkbenchPlugins();
  return (
    <>
      {plugins
        .filter(
          (p) =>
            p.enabled &&
            p.slot === "editor.tab" &&
            openPluginIds.includes(p.id),
        )
        .map((plugin) => (
          <div
            key={plugin.id}
            className="plugin-tab-panel"
            id={`plugin-panel-${plugin.id}`}
            role="tabpanel"
            aria-labelledby={`plugin-tab-${plugin.id}`}
            hidden={activeEditorTab !== plugin.id}
          >
            <PluginFrame key={plugin.revision} plugin={plugin} surface />
          </div>
        ))}
    </>
  );
}
