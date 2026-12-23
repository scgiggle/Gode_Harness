import { useEffect, useRef, useState } from "react";
import { readStored, writeStored } from "../storage";
import { disposePluginInstance, type WorkbenchPlugin } from "./types";

interface ViewState {
  open: string[];
  activeTab: string;
  seen: Record<string, string>;
}
const initial: ViewState = { open: [], activeTab: "code", seen: {} };
export const isPluginView = (plugin: WorkbenchPlugin) =>
  plugin.slot === "editor.tab" || plugin.slot === "workbench.floating";

/** 安装/更新时打开，用户关闭后不因轮询重开；视图状态与插件启用状态分别保存。 */
export function usePluginViews(plugins: WorkbenchPlugin[], ready: boolean) {
  const [views, setViews] = useState<ViewState>(() => {
    const saved = readStored("plugin-views", initial);
    return Array.isArray(saved?.open) &&
      typeof saved?.activeTab === "string" &&
      saved?.seen &&
      typeof saved.seen === "object"
      ? saved
      : initial;
  });
  const latest = useRef(plugins);
  latest.current = plugins;

  useEffect(() => {
    if (!ready) return;
    setViews((old) => {
      const surfaces = plugins.filter(isPluginView);
      const enabled = surfaces.filter((p) => p.enabled);
      const added = enabled.filter((p) => old.seen[p.id] !== p.revision);
      const open = [
        ...new Set([
          ...old.open.filter((id) => enabled.some((p) => p.id === id)),
          ...added.map((p) => p.id),
        ]),
      ];
      const newestTab = added.find((p) => p.slot === "editor.tab");
      const activeTab =
        newestTab?.id ??
        (old.activeTab === "code" ||
        open.some(
          (id) =>
            id === old.activeTab &&
            enabled.some((p) => p.id === id && p.slot === "editor.tab"),
        )
          ? old.activeTab
          : "code");
      const next = {
        open,
        activeTab,
        seen: Object.fromEntries(surfaces.map((p) => [p.id, p.revision])),
      };
      return JSON.stringify(old) === JSON.stringify(next) ? old : next;
    });
  }, [plugins, ready]);

  useEffect(() => {
    if (ready) writeStored("plugin-views", views);
  }, [views, ready]);

  function openPlugin(id: string) {
    const plugin = latest.current.find(
      (p) => p.id === id && p.enabled && isPluginView(p),
    );
    if (!plugin) return;
    setViews((old) => ({
      ...old,
      open:
        plugin.slot === "editor.tab" && old.open.includes(id)
          ? old.open
          : [...old.open.filter((key) => key !== id), id],
      activeTab: plugin.slot === "editor.tab" ? id : old.activeTab,
    }));
  }

  async function closePlugin(id: string) {
    const revision = latest.current.find((p) => p.id === id)?.revision;
    await disposePluginInstance(id);
    // 等待清理期间若插件更新，不关闭刚安装的新实例。
    if (latest.current.find((p) => p.id === id)?.revision !== revision) return;
    setViews((old) => ({
      ...old,
      open: old.open.filter((key) => key !== id),
      activeTab: old.activeTab === id ? "code" : old.activeTab,
    }));
  }

  return {
    openPluginIds: views.open,
    activeEditorTab: views.activeTab,
    openPlugin,
    closePlugin,
    activateCode: () => setViews((old) => ({ ...old, activeTab: "code" })),
  };
}
