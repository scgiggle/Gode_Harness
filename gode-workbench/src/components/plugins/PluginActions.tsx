import { Power, Trash2 } from "lucide-react";

/** 列表直接显示启停、删除操作，删除确认由管理面板处理。 */
export function PluginActions({
  title,
  enabled,
  disabled,
  onToggle,
  onRemove,
}: {
  title: string;
  enabled: boolean;
  disabled: boolean;
  onToggle: () => void;
  onRemove: () => void;
}) {
  return (
    <div className="plugin-library-actions">
      <button
        className="icon-button"
        aria-label={`${enabled ? "停用" : "启用"}插件：${title}`}
        data-tooltip={enabled ? "停用" : "启用"}
        disabled={disabled}
        onClick={onToggle}
      >
        <Power size={13} />
      </button>
      <button
        className="icon-button"
        aria-label={`删除插件：${title}`}
        data-tooltip="删除"
        disabled={disabled}
        onClick={onRemove}
      >
        <Trash2 size={13} />
      </button>
    </div>
  );
}
