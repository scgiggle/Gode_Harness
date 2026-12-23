import DOMPurify from "dompurify";
import { Marked } from "marked";

export interface SolutionCode { text: string; language: string; group?: string }
export interface SolutionMath { expression: string; display: boolean }
export interface ParsedSolution {
  fragment: DocumentFragment;
  codes: SolutionCode[][];
  maths: SolutionMath[];
}
const tags = ["p", "div", "br", "strong", "b", "em", "i", "del", "code", "pre", "blockquote", "ul", "ol", "li", "h1", "h2", "h3", "h4", "h5", "h6", "hr", "a", "img", "table", "thead", "tbody", "tr", "th", "td", "details", "summary", "span", "sub", "sup"];
const attributes = ["href", "src", "alt", "title", "start", "align", "open"];
const plainHtml = (html: string) => DOMPurify.sanitize(html, {
  ALLOWED_TAGS: tags, ALLOWED_ATTR: attributes, ALLOW_DATA_ATTR: false,
});

/** 只合并力扣标记为同一解法（例如 sol1-Java / sol1-C++）的相邻代码。 */
function codeInfo(text: string, info = ""): SolutionCode {
  const language = info.trim().split(/[\s[]/, 1)[0] || "text";
  const marker = /\[([^\]]+)\]/.exec(info)?.[1];
  const group = marker && /^[\w.+#-]{1,120}$/.test(marker)
    ? marker.replace(/-[^-]+$/, "") : undefined;
  return { text, language, group };
}

/** 先清理外部 HTML，再将可信代码/公式占位符转换成 React 组件。 */
export function parseSolutionMarkdown(content: string): ParsedSolution {
  const sourceCodes: SolutionCode[] = [], maths: SolutionMath[] = [];
  const mathMarker = (expression: string, display: boolean) => {
    const index = maths.push({ expression, display }) - 1;
    return `<${display ? "div" : "span"} data-solution-math="${index}"></${display ? "div" : "span"}>`;
  };
  const markdown = new Marked({
    gfm: true, breaks: true,
    renderer: {
      html: ({ text }) => plainHtml(text),
      code: ({ text, lang }) => {
        const index = sourceCodes.push(codeInfo(text, lang)) - 1;
        return `<pre data-solution-code="${index}"></pre>\n`;
      },
    },
    extensions: [
      {
        name: "solutionBlockMath", level: "block",
        start: (src) => src.search(/(?:^|\n) {0,3}(?:\$\$|\\\[)/),
        tokenizer(src) {
          const match = /^ {0,3}(?:\$\$([\s\S]+?)\$\$|\\\[([\s\S]+?)\\\])[ \t]*(?:\n|$)/.exec(src);
          return match ? { type: "solutionBlockMath", raw: match[0], expression: (match[1] ?? match[2]).trim() } : undefined;
        },
        renderer: token => mathMarker(String(token.expression), true),
      },
      {
        name: "solutionInlineMath", level: "inline",
        start: (src) => src.search(/\$|\\\(/),
        tokenizer(src) {
          const bracket = /^\\\(([\s\S]+?)\\\)/.exec(src);
          if (bracket) return { type: "solutionInlineMath", raw: bracket[0], expression: bracket[1], display: false };
          const display = /^\$\$([\s\S]+?)\$\$/.exec(src);
          if (display) return { type: "solutionInlineMath", raw: display[0], expression: display[1], display: true };
          // 单美元公式不跨行、不以空格开头/结尾；代码块与行内代码由 Marked 单独处理。
          const inline = /^\$(?!\s|\$)((?:\\[^\n]|[^$\n\\])+?)\$(?!\d)/.exec(src);
          if (inline && !/\s$/.test(inline[1])) return { type: "solutionInlineMath", raw: inline[0], expression: inline[1], display: false };
          return undefined;
        },
        renderer: token => mathMarker(String(token.expression), Boolean(token.display)),
      },
    ],
  });
  const fragment = DOMPurify.sanitize(markdown.parse(content, { async: false }), {
    RETURN_DOM_FRAGMENT: true, ALLOW_DATA_ATTR: false,
    ALLOWED_TAGS: tags,
    ALLOWED_ATTR: [...attributes, "data-solution-code", "data-solution-math"],
  });
  const codes: SolutionCode[][] = [];
  for (const placeholder of fragment.querySelectorAll("pre[data-solution-code]")) {
    // 已经并入前一代码组的节点不再处理。
    if (!fragment.contains(placeholder)) continue;
    const first = sourceCodes[Number(placeholder.getAttribute("data-solution-code"))];
    if (!first) continue;
    const group = [first];
    if (first.group) {
      let next = placeholder.nextSibling;
      while (next) {
        if (next.nodeType === Node.TEXT_NODE && !next.textContent?.trim()) { next = next.nextSibling; continue; }
        if (!(next instanceof HTMLElement) || !next.matches("pre[data-solution-code]")) break;
        const code = sourceCodes[Number(next.getAttribute("data-solution-code"))];
        if (!code || code.group !== first.group || group.some(item => item.language.toLowerCase() === code.language.toLowerCase())) break;
        group.push(code);
        const following = next.nextSibling;
        next.remove(); next = following;
      }
    }
    const container = document.createElement("div");
    container.setAttribute("data-solution-code-group", String(codes.push(group) - 1));
    placeholder.replaceWith(container);
  }
  return { fragment, codes, maths };
}
