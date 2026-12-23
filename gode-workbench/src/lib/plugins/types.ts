export type PluginSlotName =
  "chat.composer" | "editor.footer" | "editor.tab" | "workbench.floating";
export interface WorkbenchPlugin {
  id: string;
  title: string;
  description: string;
  /** 模型绘制的完整静态 SVG；兼容旧图标名称，缺失时使用默认拼图。 */
  icon?: string;
  slot: PluginSlotName;
  height: number;
  enabled: boolean;
  revision: string;
  updatedAt: string;
  runtime: {
    revision: string;
    status: "waiting-client" | "active" | "failed" | "disabled";
    error: string;
  };
}
export type PluginAction = "list" | "enable" | "disable" | "remove" | "report";
export interface PluginParams {
  id?: string;
  revision?: string;
  status?: string;
  error?: string;
}

// 插件实例主动参与卸载，宿主最多等待 300ms，然后销毁 iframe 及其全部定时器。
const instances = new Map<
  string,
  { dispose: () => Promise<void>; report: () => void }
>();
export function registerPluginInstance(
  id: string,
  dispose: () => Promise<void>,
  report: () => void,
) {
  const instance = { dispose, report };
  instances.set(id, instance);
  return () => {
    if (instances.get(id) === instance) instances.delete(id);
  };
}
export async function disposePluginInstance(id: string) {
  await instances.get(id)?.dispose();
}
export function reportPluginInstance(id: string) {
  instances.get(id)?.report();
}
