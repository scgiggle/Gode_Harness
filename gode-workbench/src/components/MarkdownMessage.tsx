import { useMemo } from "react";
import DOMPurify from "dompurify";
import { Marked } from "marked";
import { problemSlugFromHref } from "../lib/chat/problemLinks";

function escapeHtml(text: string) {
  return text
    .replaceAll("&", "&amp;")
    .replaceAll("<", "&lt;")
    .replaceAll(">", "&gt;");
}

const markdown = new Marked({
  gfm: true,
  breaks: true,
  renderer: {
    // Model text may contain HTML examples; display them as text, never execute them.
    html: ({ text }) => escapeHtml(text),
    image: ({ text }) => escapeHtml(text),
  },
});

/** Render complete replies and partial streamed Markdown with the same styles. */
export function MarkdownMessage({ text, onOpenProblem }: { text: string; onOpenProblem?: (slug: string) => void }) {
  const html = useMemo(
    () =>
      DOMPurify.sanitize(markdown.parse(text, { async: false }), {
        ALLOWED_TAGS: [
          "p",
          "br",
          "strong",
          "em",
          "del",
          "code",
          "pre",
          "blockquote",
          "ul",
          "ol",
          "li",
          "h1",
          "h2",
          "h3",
          "h4",
          "h5",
          "h6",
          "hr",
          "a",
          "table",
          "thead",
          "tbody",
          "tr",
          "th",
          "td",
        ],
        ALLOWED_ATTR: ["href", "title", "class", "start", "align"],
      }),
    [text],
  );
  return (
    <div
      className="message-body message-markdown"
      onClick={event => {
        const anchor = event.target instanceof Element ? event.target.closest("a[href]") : null;
        if (!anchor || !event.currentTarget.contains(anchor) || !onOpenProblem) return;
        const slug = problemSlugFromHref(anchor.getAttribute("href") ?? "");
        if (!slug) return;
        event.preventDefault();
        onOpenProblem(slug);
      }}
      dangerouslySetInnerHTML={{ __html: html }}
    />
  );
}
