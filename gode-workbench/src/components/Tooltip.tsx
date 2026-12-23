import { useEffect, useId, useLayoutEffect, useRef, useState } from "react";
import { createPortal } from "react-dom";

/** Shared tooltips for the workbench; native title bubbles cannot be styled. */
export function Tooltip() {
  const id = useId();
  const [anchor, setAnchor] = useState<HTMLElement | null>(null);
  const bubble = useRef<HTMLDivElement>(null);

  useEffect(() => {
    let timer: ReturnType<typeof setTimeout> | undefined;
    let target: HTMLElement | null = null;
    function hide() {
      clearTimeout(timer);
      target = null;
      setAnchor(null);
    }
    function show(element: EventTarget | null, delay: number) {
      const next =
        element instanceof Element
          ? element.closest<HTMLElement>("[data-tooltip]")
          : null;
      if (!next || next.matches(":disabled") || !next.dataset.tooltip) return;
      if (next === target) return;
      hide();
      target = next;
      timer = setTimeout(() => {
        if (next.isConnected) setAnchor(next);
      }, delay);
    }
    function over(event: PointerEvent) {
      if (event.pointerType !== "touch") show(event.target, 450);
    }
    function out(event: PointerEvent) {
      if (
        target &&
        !(
          event.relatedTarget instanceof Node &&
          target.contains(event.relatedTarget)
        )
      )
        hide();
    }
    function focus(event: FocusEvent) {
      if (
        event.target instanceof Element &&
        event.target.matches(":focus-visible")
      )
        show(event.target, 0);
    }
    document.addEventListener("pointerover", over);
    document.addEventListener("pointerout", out);
    document.addEventListener("pointerdown", hide);
    document.addEventListener("focusin", focus);
    document.addEventListener("focusout", hide);
    document.addEventListener("keydown", hide);
    window.addEventListener("scroll", hide, true);
    window.addEventListener("resize", hide);
    window.addEventListener("blur", hide);
    return () => {
      clearTimeout(timer);
      document.removeEventListener("pointerover", over);
      document.removeEventListener("pointerout", out);
      document.removeEventListener("pointerdown", hide);
      document.removeEventListener("focusin", focus);
      document.removeEventListener("focusout", hide);
      document.removeEventListener("keydown", hide);
      window.removeEventListener("scroll", hide, true);
      window.removeEventListener("resize", hide);
      window.removeEventListener("blur", hide);
    };
  }, []);

  useLayoutEffect(() => {
    const node = bubble.current;
    if (!anchor || !node) return;
    const rect = anchor.getBoundingClientRect();
    const gap = 8;
    const left = Math.max(
      gap,
      Math.min(
        rect.left + (rect.width - node.offsetWidth) / 2,
        window.innerWidth - node.offsetWidth - gap,
      ),
    );
    const below = rect.bottom + gap;
    const top =
      below + node.offsetHeight <= window.innerHeight - gap
        ? below
        : Math.max(gap, rect.top - node.offsetHeight - gap);
    node.style.left = `${left}px`;
    node.style.top = `${top}px`;
    node.style.visibility = "visible";
    const previous = anchor.getAttribute("aria-describedby");
    anchor.setAttribute(
      "aria-describedby",
      [previous, id].filter(Boolean).join(" "),
    );
    return () => {
      if (previous) anchor.setAttribute("aria-describedby", previous);
      else anchor.removeAttribute("aria-describedby");
    };
  }, [anchor, id]);

  if (!anchor) return null;
  // Portals inside a modal stay above its native backdrop.
  return createPortal(
    <div ref={bubble} id={id} role="tooltip" className="workbench-tooltip">
      {anchor.dataset.tooltip}
    </div>,
    anchor.closest("dialog[open]") ?? document.body,
  );
}
