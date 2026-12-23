import { useRef } from "react";

export function ResizeHandle({
  label,
  value,
  min,
  max,
  orientation = "vertical",
  reverse = false,
  onChange,
}: {
  label: string;
  value: number;
  min: number;
  max: number;
  orientation?: "vertical" | "horizontal";
  reverse?: boolean;
  onChange: (value: number) => void;
}) {
  const drag = useRef<{ position: number; value: number } | null>(null);
  const horizontal = orientation === "horizontal";
  const clamp = (next: number) => Math.max(min, Math.min(max, next));
  return (
    <div
      className={`resize-handle${horizontal ? " resize-handle-horizontal" : ""}`}
      role="separator"
      aria-label={label}
      aria-orientation={orientation}
      aria-valuenow={value}
      aria-valuemin={min}
      aria-valuemax={max}
      tabIndex={0}
      onPointerDown={(event) => {
        if (event.button !== 0) return;
        event.preventDefault();
        event.currentTarget.focus();
        event.currentTarget.setPointerCapture(event.pointerId);
        drag.current = {
          position: horizontal ? event.clientY : event.clientX,
          value,
        };
      }}
      onPointerMove={(event) => {
        if (drag.current)
          onChange(
            clamp(
              drag.current.value +
                ((horizontal ? event.clientY : event.clientX) -
                  drag.current.position) *
                  (reverse ? -1 : 1),
            ),
          );
      }}
      onPointerUp={(event) => {
        drag.current = null;
        if (event.currentTarget.hasPointerCapture(event.pointerId)) {
          event.currentTarget.releasePointerCapture(event.pointerId);
        }
      }}
      onPointerCancel={() => {
        drag.current = null;
      }}
      onLostPointerCapture={() => {
        drag.current = null;
      }}
      onKeyDown={(event) => {
        const decreaseKey = horizontal ? "ArrowUp" : "ArrowLeft";
        const increaseKey = horizontal ? "ArrowDown" : "ArrowRight";
        if (event.key === decreaseKey || event.key === increaseKey) {
          event.preventDefault();
          onChange(
            clamp(
              value +
                (event.key === increaseKey ? 12 : -12) * (reverse ? -1 : 1),
            ),
          );
        } else if (event.key === "Home" || event.key === "End") {
          event.preventDefault();
          onChange(event.key === "Home" ? min : max);
        }
      }}
    />
  );
}
