import { useWorkbenchPlugins } from "../../lib/plugins/WorkbenchPluginProvider";
import type { PluginSlotName } from "../../lib/plugins/types";
import { PluginFrame } from "./PluginFrame";

export function PluginSlot({ slot }: { slot: PluginSlotName }) {
  const { plugins } = useWorkbenchPlugins();
  const visible = plugins.filter((p) => p.enabled && p.slot === slot);
  if (!visible.length) return null;
  return (
    <div className={`plugin-slot plugin-slot-${slot.replace(".", "-")}`}>
      {visible.map((plugin) => (
        <PluginFrame key={`${plugin.id}:${plugin.revision}`} plugin={plugin} />
      ))}
    </div>
  );
}
