import { createElement, useEffect, useMemo, useState, type ReactNode } from "react";
import { ImageOff } from "lucide-react";
import katex from "katex";
import "katex/dist/katex.min.css";
import { parseSolutionMarkdown, type SolutionMath } from "../../lib/solutions/markdown";
import { leetcodeImageUrl, solutionVideoReference } from "../../lib/solutions/media";
import { SolutionCodeBlock } from "./SolutionCodeBlock";
import { Modal } from "../Modal";
import { SolutionVideo } from "./SolutionVideo";

function MathContent({ expression, display }: SolutionMath) {
  const html = useMemo(() => katex.renderToString(expression, {
    displayMode: display, throwOnError: false, trust: false, strict: "ignore",
    maxExpand: 1000, maxSize: 20, output: "htmlAndMathml",
  }), [expression, display]);
  return <span className={`solution-math${display ? " is-display" : ""}`} dangerouslySetInnerHTML={{ __html: html }} />;
}
function SolutionImage({ src, alt, onPreview }: { src: string; alt: string; onPreview: () => void }) {
  const [failed, setFailed] = useState(false);
  return failed ? <span className="solution-image-unavailable"><ImageOff size={15} />{alt || "图片暂时无法加载"}</span>
    : <img className="solution-content-image" src={src} alt={alt} loading="lazy" referrerPolicy="no-referrer"
      onError={() => setFailed(true)} tabIndex={0} role="button" aria-label={`放大图片：${alt || "题解图片"}`}
      onClick={event => { event.preventDefault(); event.stopPropagation(); onPreview(); }}
      onKeyDown={event => { if (["Enter", " "].includes(event.key)) { event.preventDefault(); onPreview(); } }} />;
}

export function SolutionContent({ content, baseUrl, preferredLanguage, article, active, allowVideos = true }: {
  content: string; baseUrl: string; preferredLanguage: string;
  article: { problemSlug: string; slug: string }; active: boolean;
  allowVideos?: boolean;
}) {
  const parsed = useMemo(() => parseSolutionMarkdown(content), [content]);
  const [preview, setPreview] = useState<{ src: string; alt: string }>();
  useEffect(() => { setPreview(undefined); }, [content]);
  function render(node: Node, key: string): ReactNode {
    if (node.nodeType === Node.TEXT_NODE) return node.textContent;
    if (!(node instanceof HTMLElement)) return null;
    const codeGroup = node.getAttribute("data-solution-code-group");
    if (codeGroup !== null) return <SolutionCodeBlock key={key} codes={parsed.codes[Number(codeGroup)]} preferredLanguage={preferredLanguage} />;
    const math = node.getAttribute("data-solution-math");
    if (math !== null) return <MathContent key={key} {...parsed.maths[Number(math)]} />;
    const tag = node.tagName.toLowerCase();
    if (tag === "img") {
      const alt = node.getAttribute("alt") || "";
      const reference = solutionVideoReference(node.getAttribute("src") || "");
      if (reference) return allowVideos
        ? <SolutionVideo key={key} reference={reference} title={alt} originalUrl={baseUrl} article={article} active={active} />
        : <a key={key} href={baseUrl} target="_blank" rel="noreferrer">在力扣查看视频</a>;
      const src = leetcodeImageUrl(node.getAttribute("src") || "", baseUrl);
      if (src) return <SolutionImage key={key} src={src} alt={alt} onPreview={() => setPreview({ src, alt })} />;
      return alt ? <span key={key} className="solution-image-unavailable"><ImageOff size={15} />{alt}<a href={baseUrl} target="_blank" rel="noreferrer">查看原文</a></span> : null;
    }
    const props: Record<string, unknown> = { key };
    for (const name of ["title", "alt", "start", "open"]) {
      const value = node.getAttribute(name);
      if (value !== null && (name !== "start" || Number.isSafeInteger(Number(value))))
        props[name] = name === "open" ? true : name === "start" ? Number(value) : value;
    }
    if (tag === "a") {
      const href = node.getAttribute("href");
      if (href) try {
        const url = new URL(href, baseUrl);
        if (url.protocol === "https:" && !url.username && !url.password) {
          props.href = url.href; props.target = "_blank"; props.rel = "noreferrer noopener";
        }
      } catch { /* 无效链接保留可读文字。 */ }
    }
    const align = node.getAttribute("align");
    if (align && ["left", "center", "right", "justify"].includes(align)) props.style = { textAlign: align };
    if (["br", "hr"].includes(tag)) return createElement(tag, props);
    return createElement(tag, props, Array.from(node.childNodes, (child, index) => render(child, `${key}-${index}`)));
  }
  return <>
    <div className="message-markdown solution-article-body">{Array.from(parsed.fragment.childNodes, (node, index) => render(node, String(index)))}</div>
    {preview && <Modal title={preview.alt || "题解图片"} wide onClose={() => setPreview(undefined)}>
      <div className="solution-image-preview"><img src={preview.src} alt={preview.alt} referrerPolicy="no-referrer" /></div>
    </Modal>}
  </>;
}
