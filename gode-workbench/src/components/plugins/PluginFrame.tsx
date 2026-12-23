import { useEffect, useRef, useState } from "react";
import { readStored, writeStored } from "../../lib/storage";
import {
  registerPluginInstance,
  type WorkbenchPlugin,
} from "../../lib/plugins/types";

/** 插件只获得自己的状态和主题；所有消息都验证 iframe 来源及安装 revision。 */
export function PluginFrame({
  plugin,
  surface = false,
}: {
  plugin: WorkbenchPlugin;
  surface?: boolean;
}) {
  const frame = useRef<HTMLIFrameElement>(null);
  const [error, setError] = useState("");
  useEffect(() => {
    let disposed = false;
    let release: (() => void) | undefined;
    let lastStatus = "waiting-client";
    let lastError = "";
    const send = (type: string, extra = {}) =>
      frame.current?.contentWindow?.postMessage(
        {
          channel: "gode-host",
          id: plugin.id,
          revision: plugin.revision,
          type,
          ...extra,
        },
        "*",
      );
    const theme = () => {
      const style = getComputedStyle(document.documentElement);
      return {
        mode: document.documentElement.dataset.theme || "light",
        values: Object.fromEntries(
          ["--bg", "--text", "--muted", "--accent", "--border"].map((key) => [
            key,
            style.getPropertyValue(key),
          ]),
        ),
      };
    };
    const report = (status: string, detail = "") => {
      lastStatus = status;
      lastError = detail;
      void window.godeDesktop
        ?.plugins("report", {
          id: plugin.id,
          revision: plugin.revision,
          status,
          error: detail,
        })
        .catch(() => {});
    };
    const timeout = setTimeout(() => {
      setError("插件未能启动，可在对话中让助手检查并修复。");
      report("failed", "插件启动超时");
    }, 10000);
    async function message(event: MessageEvent) {
      const m = event.data;
      if (
        event.source !== frame.current?.contentWindow ||
        m?.channel !== "gode-plugin" ||
        m.id !== plugin.id ||
        m.revision !== plugin.revision
      )
        return;
      if (m.type === "disposed") {
        release?.();
        return;
      }
      if (disposed && m.type !== "state") return;
      if (m.type === "boot")
        send("init", {
          state: readStored(`plugin-state.${plugin.id}`, null),
          ...theme(),
        });
      if (m.type === "active") {
        clearTimeout(timeout);
        setError("");
        report("active");
      }
      if (m.type === "failed") {
        clearTimeout(timeout);
        const detail = String(m.error).slice(0, 1000);
        setError(detail);
        report("failed", detail);
      }
      if (m.type === "state") {
        let failure = "";
        try {
          const encoded = JSON.stringify(m.value);
          if (!encoded || encoded.length > 32768)
            throw new Error("插件状态超过大小限制");
          if (!writeStored(`plugin-state.${plugin.id}`, m.value))
            throw new Error("插件状态保存失败");
        } catch (e) {
          failure = e instanceof Error ? e.message : "插件状态保存失败";
        }
        send("state-result", { requestId: m.requestId, error: failure });
      }
    }
    window.addEventListener("message", message);
    const observer = new MutationObserver(() => send("theme", theme()));
    observer.observe(document.documentElement, {
      attributes: true,
      attributeFilter: ["data-theme"],
    });
    let disposeTask: Promise<void> | undefined;
    const unregister = registerPluginInstance(
      plugin.id,
      () => {
        if (disposeTask) return disposeTask;
        disposed = true;
        clearTimeout(timeout);
        disposeTask = new Promise<void>((resolve) => {
          const timer = setTimeout(resolve, 300);
          release = () => {
            clearTimeout(timer);
            resolve();
          };
          send("dispose");
        });
        return disposeTask;
      },
      () => {
        if (!disposed && lastStatus !== "waiting-client")
          report(lastStatus, lastError);
      },
    );
    return () => {
      clearTimeout(timeout);
      release?.();
      unregister();
      observer.disconnect();
      window.removeEventListener("message", message);
      report("waiting-client");
    };
  }, [plugin.id, plugin.revision]);
  return (
    <section
      className={`workbench-plugin${surface ? " workbench-plugin-surface" : ""}`}
      data-plugin-id={plugin.id}
      aria-label={plugin.title}
    >
      {!surface && <div className="workbench-plugin-title">{plugin.title}</div>}
      {error && (
        <p className="workbench-plugin-error" role="alert">
          {error}
        </p>
      )}
      <iframe
        ref={frame}
        title={plugin.title}
        sandbox="allow-scripts"
        referrerPolicy="no-referrer"
        src={`gode://plugins/${plugin.id}/${plugin.revision}`}
        style={surface ? undefined : { height: plugin.height }}
      />
    </section>
  );
}
