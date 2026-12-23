import { useState } from "react";
import {
  BookOpen,
  Bookmark,
  Brain,
  Calculator,
  CalendarDays,
  ChartColumn,
  Code2,
  Coffee,
  Lightbulb,
  ListChecks,
  NotebookPen,
  Search,
  StickyNote,
  Target,
  Terminal,
  Timer,
  Trophy,
  type LucideIcon,
} from "lucide-react";
import { PluginIcon } from "./PluginIcon";

// 仅兼容旧插件已经保存的图标名称，新插件使用模型绘制的 SVG。
const legacyArtwork: Record<string, { Icon: LucideIcon; color: string }> = {
  timer: { Icon: Timer, color: "var(--java-file)" },
  notebook: { Icon: NotebookPen, color: "var(--python-file)" },
  "book-open": { Icon: BookOpen, color: "var(--python-file)" },
  "list-checks": { Icon: ListChecks, color: "var(--success)" },
  "chart-column": { Icon: ChartColumn, color: "var(--success)" },
  calculator: { Icon: Calculator, color: "var(--accent)" },
  calendar: { Icon: CalendarDays, color: "var(--java-file)" },
  target: { Icon: Target, color: "var(--accent)" },
  trophy: { Icon: Trophy, color: "var(--bookmark)" },
  lightbulb: { Icon: Lightbulb, color: "var(--bookmark)" },
  code: { Icon: Code2, color: "var(--python-file)" },
  terminal: { Icon: Terminal, color: "var(--success)" },
  search: { Icon: Search, color: "var(--accent)" },
  bookmark: { Icon: Bookmark, color: "var(--bookmark)" },
  brain: { Icon: Brain, color: "var(--python-file)" },
  coffee: { Icon: Coffee, color: "var(--java-file)" },
  "sticky-note": { Icon: StickyNote, color: "var(--bookmark)" },
};

export function PluginArtwork({
  icon,
  enabled,
}: {
  icon?: string;
  enabled: boolean;
}) {
  const [failedIcon, setFailedIcon] = useState<string>();
  const svg = icon?.trim();
  const generated = Boolean(
    svg?.startsWith("<svg") && svg.length <= 16_000 && icon !== failedIcon,
  );
  const selected =
    icon && Object.hasOwn(legacyArtwork, icon)
      ? legacyArtwork[icon]
      : undefined;
  const Icon = selected?.Icon ?? PluginIcon;
  return (
    <span
      className="plugin-library-icon"
      data-icon={generated ? "generated" : selected ? icon : "puzzle"}
      style={{
        color: enabled ? (selected?.color ?? "var(--accent)") : "var(--faint)",
      }}
      aria-hidden="true"
    >
      {generated ? (
        <img
          className="plugin-generated-icon"
          src={`data:image/svg+xml;charset=utf-8,${encodeURIComponent(svg!)}`}
          width={40}
          height={40}
          alt=""
          draggable={false}
          onError={() => setFailedIcon(icon)}
        />
      ) : (
        <Icon size={36} strokeWidth={1.5} />
      )}
    </span>
  );
}
