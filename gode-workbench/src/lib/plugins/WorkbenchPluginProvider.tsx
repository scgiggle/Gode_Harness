import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useRef,
  useState,
  type ReactNode,
} from "react";
import {
  disposePluginInstance,
  reportPluginInstance,
  type WorkbenchPlugin,
} from "./types";
import { usePluginViews } from "./usePluginViews";

interface PluginContextValue extends ReturnType<typeof usePluginViews> {
  plugins: WorkbenchPlugin[];
  error: string;
  refresh: () => Promise<void>;
  change: (
    action: "enable" | "disable" | "remove",
    id: string,
  ) => Promise<void>;
}
const Context = createContext<PluginContextValue | null>(null);
export function useWorkbenchPlugins() {
  const context = useContext(Context);
  if (!context) throw new Error("缺少 WorkbenchPluginProvider");
  return context;
}

export function WorkbenchPluginProvider({ children }: { children: ReactNode }) {
  const [plugins, setPlugins] = useState<WorkbenchPlugin[]>([]);
  const [error, setError] = useState("");
  const [ready, setReady] = useState(false);
  const views = usePluginViews(plugins, ready);
  const current = useRef<WorkbenchPlugin[]>([]);
  const mounted = useRef(false);
  const running = useRef<Promise<void> | null>(null);
  const refresh = useCallback(async () => {
    if (running.current) return running.current;
    const bridge = window.godeDesktop?.plugins;
    if (!bridge) return;
    const task = (async () => {
      try {
        const result = await bridge("list");
        if (!mounted.current) return;
        const changed = current.current.filter(
          (old) =>
            old.enabled &&
            !result.plugins.some(
              (p) =>
                p.id === old.id && p.enabled && p.revision === old.revision,
            ),
        );
        await Promise.all(changed.map((p) => disposePluginInstance(p.id)));
        if (!mounted.current) return;
        current.current = result.plugins;
        // Java 后端单独重启时，已在页面运行的 iframe 重新提交自身状态。
        for (const plugin of result.plugins)
          if (plugin.enabled && plugin.runtime.status === "waiting-client")
            reportPluginInstance(plugin.id);
        setPlugins(result.plugins);
        setReady(true);
        setError("");
      } catch (failure) {
        if (mounted.current)
          setError(
            failure instanceof Error
              ? failure.message.replace(
                  /^Error invoking remote method '[^']+': (Error: )?/,
                  "",
                )
              : "插件服务未连接",
          );
      }
    })();
    running.current = task;
    try {
      await task;
    } finally {
      if (running.current === task) running.current = null;
    }
  }, []);

  useEffect(() => {
    mounted.current = true;
    void refresh();
    const timer = setInterval(() => void refresh(), 3000);
    const unsubscribe = window.godeDesktop?.onChatEvent((frame) => {
      if (
        (frame.type === "tool" && frame.status !== "running") ||
        frame.type === "done"
      )
        void refresh();
    });
    const focus = () => void refresh();
    window.addEventListener("focus", focus);
    return () => {
      mounted.current = false;
      clearInterval(timer);
      unsubscribe?.();
      window.removeEventListener("focus", focus);
    };
  }, [refresh]);

  async function change(action: "enable" | "disable" | "remove", id: string) {
    const bridge = window.godeDesktop?.plugins;
    if (!bridge) throw new Error("请在桌面应用中管理插件");
    await bridge(action, { id });
    await refresh();
  }
  return (
    <Context.Provider value={{ plugins, error, refresh, change, ...views }}>
      {children}
    </Context.Provider>
  );
}
