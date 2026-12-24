import { useEffect, useId, useLayoutEffect, useRef, useState } from "react";
import { createPortal } from "react-dom";
import { Check, ChevronDown } from "lucide-react";

export interface SelectOption {
  value: string;
  label: string;
  tone?: "easy" | "medium" | "hard";
}

/** 保持焦点在触发按钮；方向键预览，Enter 确认，Escape 取消。 */
export function Select({
  label,
  value,
  options,
  onChange,
  className = "",
  disabled = false,
}: {
  label: string;
  value: string;
  options: readonly SelectOption[];
  onChange: (value: string) => void;
  className?: string;
  disabled?: boolean;
}) {
  const id = useId();
  const trigger = useRef<HTMLButtonElement>(null);
  const menu = useRef<HTMLDivElement>(null);
  const [open, setOpen] = useState(false);
  const selectedIndex = Math.max(
    0,
    options.findIndex((option) => option.value === value),
  );
  const [active, setActive] = useState(selectedIndex);
  const [position, setPosition] = useState({
    top: 0,
    left: 0,
    width: 160,
    maxHeight: 300,
  });
  const selected = options[selectedIndex];
  const optionValues = options.map(option => option.value).join("\0");

  useEffect(() => {
    setOpen(false);
    setActive(selectedIndex);
  }, [value, optionValues, disabled, selectedIndex]);

  useLayoutEffect(() => {
    if (!open) return;
    function place() {
      const rect = trigger.current?.getBoundingClientRect();
      if (!rect) return;
      const width = Math.min(Math.max(rect.width, 160), window.innerWidth - 24);
      const height = Math.min(options.length * 38 + 12, 300);
      const below = window.innerHeight - rect.bottom - 16;
      const above = rect.top - 16;
      const placeAbove = below < height && above > below;
      const maxHeight = Math.max(76, Math.min(300, placeAbove ? above : below));
      setPosition({
        top: placeAbove
          ? Math.max(12, rect.top - Math.min(height, maxHeight) - 6)
          : rect.bottom + 6,
        left: Math.max(12, Math.min(rect.left, window.innerWidth - width - 12)),
        width,
        maxHeight,
      });
    }
    place();
    window.addEventListener("resize", place);
    window.addEventListener("scroll", place, true);
    return () => {
      window.removeEventListener("resize", place);
      window.removeEventListener("scroll", place, true);
    };
  }, [open, options.length]);

  useEffect(() => {
    if (!open) return;
    function outside(event: PointerEvent) {
      if (
        !trigger.current?.contains(event.target as Node) &&
        !menu.current?.contains(event.target as Node)
      )
        setOpen(false);
    }
    document.addEventListener("pointerdown", outside);
    return () => document.removeEventListener("pointerdown", outside);
  }, [open]);

  useEffect(() => {
    if (open)
      menu.current
        ?.querySelector(`[data-option-index="${active}"]`)
        ?.scrollIntoView({ block: "nearest" });
  }, [active, open]);

  function choose(index: number) {
    if (disabled || !options[index]) return;
    onChange(options[index].value);
    setOpen(false);
    trigger.current?.focus({ preventScroll: true });
  }

  return (
    <>
      <button
        ref={trigger}
        type="button"
        disabled={disabled}
        className={`select-trigger ${open ? "is-open" : ""} ${className}`}
        role="combobox"
        aria-label={label}
        aria-expanded={open}
        aria-haspopup="listbox"
        aria-controls={open ? id : undefined}
        aria-activedescendant={open ? `${id}-${active}` : undefined}
        onClick={() => {
          setActive(selectedIndex);
          setOpen((wasOpen) => !wasOpen);
        }}
        onBlur={(event) => {
          if (!menu.current?.contains(event.relatedTarget as Node))
            setOpen(false);
        }}
        onKeyDown={(event) => {
          if (
            [
              "ArrowDown",
              "ArrowUp",
              "Home",
              "End",
              "Enter",
              " ",
              "Escape",
            ].includes(event.key)
          )
            event.preventDefault();
          if (event.key === "Escape") {
            setOpen(false);
            return;
          }
          if (event.key === "Tab") {
            setOpen(false);
            return;
          }
          if (event.key === "Enter" || event.key === " ") {
            if (open) choose(active);
            else {
              setActive(selectedIndex);
              setOpen(true);
            }
            return;
          }
          if (event.key === "Home" || event.key === "End") {
            setOpen(true);
            setActive(event.key === "Home" ? 0 : options.length - 1);
            return;
          }
          if (event.key === "ArrowDown" || event.key === "ArrowUp") {
            setOpen(true);
            setActive((index) =>
              open
                ? (index +
                    (event.key === "ArrowDown" ? 1 : -1) +
                    options.length) %
                  options.length
                : selectedIndex,
            );
          }
        }}
      >
        {selected?.tone && <span className={`select-dot ${selected.tone}`} />}
        <span className="select-value">{selected?.label}</span>
        <ChevronDown size={14} className="select-chevron" />
      </button>
      {open && !disabled &&
        createPortal(
          <div
            ref={menu}
            id={id}
            role="listbox"
            aria-label={label}
            className="select-menu"
            style={position}
            onPointerDown={(event) => event.preventDefault()}
          >
            {options.map((option, index) => (
              <div
                key={option.value}
                id={`${id}-${index}`}
                role="option"
                aria-selected={option.value === value}
                data-option-index={index}
                className={`select-option ${active === index ? "is-active" : ""} ${option.value === value ? "is-selected" : ""}`}
                onPointerMove={() => setActive(index)}
                onClick={() => choose(index)}
              >
                {option.tone && (
                  <span className={`select-dot ${option.tone}`} />
                )}
                <span>{option.label}</span>
                {option.value === value && <Check size={14} />}
              </div>
            ))}
          </div>,
          trigger.current?.closest("dialog") ?? document.body,
        )}
    </>
  );
}
