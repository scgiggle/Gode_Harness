import {
  useEffect,
  useRef,
  useState,
  type PointerEvent as ReactPointerEvent,
} from "react";
import { createPortal } from "react-dom";
import { X } from "lucide-react";
import { useWorkbenchPlugins } from "../../lib/plugins/WorkbenchPluginProvider";
import type { WorkbenchPlugin } from "../../lib/plugins/types";
import { readStored, writeStored } from "../../lib/storage";
import { PluginArtwork } from "./PluginArtwork";
import { PluginFrame } from "./PluginFrame";

interface Bounds {
  x: number;
  y: number;
  width: number;
  height: number;
}
function fit(bounds: Bounds): Bounds {
  const availableWidth = Math.max(1, window.innerWidth - 16);
  const availableHeight = Math.max(1, window.innerHeight - 80);
  const width = Math.min(
    availableWidth,
    Math.max(Math.min(280, availableWidth), bounds.width),
  );
  const height = Math.min(
    availableHeight,
    Math.max(Math.min(160, availableHeight), bounds.height),
  );
  return {
    width,
    height,
    x: Math.max(8, Math.min(bounds.x, window.innerWidth - width - 8)),
    y: Math.max(52, Math.min(bounds.y, window.innerHeight - height - 28)),
  };
}

export function PluginFloatingWindows() {
  const { plugins, openPluginIds } = useWorkbenchPlugins();
  return createPortal(
    <>
      {plugins
        .filter(
          (p) =>
            p.enabled &&
            p.slot === "workbench.floating" &&
            openPluginIds.includes(p.id),
        )
        .map((plugin) => (
          <FloatingWindow
            key={`${plugin.id}:${plugin.revision}`}
            plugin={plugin}
            order={openPluginIds.indexOf(plugin.id)}
          />
        ))}
    </>,
    document.body,
  );
}

function FloatingWindow({
  plugin,
  order,
}: {
  plugin: WorkbenchPlugin;
  order: number;
}) {
  const { openPlugin, closePlugin } = useWorkbenchPlugins();
  const [bounds, setBounds] = useState<Bounds>(() => {
    const fallback = {
      x: window.innerWidth - 460 - (order % 5) * 20,
      y: 100 + (order % 5) * 28,
      width: 420,
      height: plugin.height + 36,
    };
    const saved = readStored<Bounds>(`plugin-window.${plugin.id}`, fallback);
    return fit(
      saved &&
        [saved.x, saved.y, saved.width, saved.height].every(Number.isFinite)
        ? saved
        : fallback,
    );
  });
  const latest = useRef(bounds);
  latest.current = bounds;
  const drag = useRef<{
    x: number;
    y: number;
    bounds: Bounds;
    resize: boolean;
  } | null>(null);
  const [interacting, setInteracting] = useState(false);
  const [closing, setClosing] = useState(false);
  useEffect(() => {
    const resized = () => setBounds((old) => fit(old));
    window.addEventListener("resize", resized);
    return () => {
      window.removeEventListener("resize", resized);
      writeStored(`plugin-window.${plugin.id}`, latest.current);
    };
  }, [plugin.id]);
  useEffect(() => {
    const timer = setTimeout(
      () => writeStored(`plugin-window.${plugin.id}`, bounds),
      150,
    );
    return () => clearTimeout(timer);
  }, [bounds, plugin.id]);

  function start(event: ReactPointerEvent<HTMLButtonElement>, resize: boolean) {
    if (event.button !== 0) return;
    event.preventDefault();
    event.currentTarget.focus();
    event.currentTarget.setPointerCapture(event.pointerId);
    drag.current = { x: event.clientX, y: event.clientY, bounds, resize };
    setInteracting(true);
  }
  function move(event: ReactPointerEvent<HTMLButtonElement>) {
    const from = drag.current;
    if (!from) return;
    const dx = event.clientX - from.x,
      dy = event.clientY - from.y;
    setBounds(
      fit(
        from.resize
          ? {
              ...from.bounds,
              width: from.bounds.width + dx,
              height: from.bounds.height + dy,
            }
          : { ...from.bounds, x: from.bounds.x + dx, y: from.bounds.y + dy },
      ),
    );
  }
  function end() {
    drag.current = null;
    setInteracting(false);
  }
  const pointerEvents = {
    onPointerMove: move,
    onPointerUp: end,
    onPointerCancel: end,
    onLostPointerCapture: end,
  };
  function keyboard(
    event: React.KeyboardEvent<HTMLButtonElement>,
    resize: boolean,
  ) {
    if (
      !["ArrowLeft", "ArrowRight", "ArrowUp", "ArrowDown"].includes(event.key)
    )
      return;
    event.preventDefault();
    const distance = event.shiftKey ? 32 : 10;
    const dx =
      event.key === "ArrowRight"
        ? distance
        : event.key === "ArrowLeft"
          ? -distance
          : 0;
    const dy =
      event.key === "ArrowDown"
        ? distance
        : event.key === "ArrowUp"
          ? -distance
          : 0;
    setBounds((old) =>
      fit(
        resize
          ? { ...old, width: old.width + dx, height: old.height + dy }
          : { ...old, x: old.x + dx, y: old.y + dy },
      ),
    );
  }
  return (
    <section
      className={`plugin-floating-window ${interacting ? "is-interacting" : ""}`}
      role="dialog"
      aria-modal={false}
      aria-label={plugin.title}
      data-plugin-window={plugin.id}
      style={{
        left: bounds.x,
        top: bounds.y,
        width: bounds.width,
        height: bounds.height,
        zIndex: 40 + order,
      }}
      onPointerDownCapture={() => openPlugin(plugin.id)}
      onFocusCapture={() => openPlugin(plugin.id)}
    >
      <header className="plugin-floating-heading">
        <button
          className="plugin-floating-drag"
          aria-label={`移动窗口：${plugin.title}`}
          data-tooltip="拖动移动 · 方向键微调"
          onPointerDown={(event) => start(event, false)}
          onKeyDown={(event) => keyboard(event, false)}
          {...pointerEvents}
        >
          <PluginArtwork icon={plugin.icon} enabled />
          <span>{plugin.title}</span>
        </button>
        <button
          className="icon-button"
          aria-label={`关闭窗口：${plugin.title}`}
          data-tooltip="关闭窗口"
          disabled={closing}
          onClick={() => {
            setClosing(true);
            void closePlugin(plugin.id);
          }}
        >
          <X size={14} />
        </button>
      </header>
      <PluginFrame plugin={plugin} surface />
      <button
        className="plugin-floating-resize"
        aria-label={`调整窗口大小：${plugin.title}`}
        data-tooltip="拖动调整大小 · 方向键微调"
        onPointerDown={(event) => start(event, true)}
        onKeyDown={(event) => keyboard(event, true)}
        {...pointerEvents}
      >
        <span />
      </button>
    </section>
  );
}
