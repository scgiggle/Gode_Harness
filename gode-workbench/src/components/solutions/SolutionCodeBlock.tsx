import { useEffect, useId, useMemo, useRef, useState } from "react";
import { Check, Copy } from "lucide-react";
import hljs from "highlight.js/lib/core";
import java from "highlight.js/lib/languages/java";
import python from "highlight.js/lib/languages/python";
import cpp from "highlight.js/lib/languages/cpp";
import javascript from "highlight.js/lib/languages/javascript";
import typescript from "highlight.js/lib/languages/typescript";
import go from "highlight.js/lib/languages/go";
import rust from "highlight.js/lib/languages/rust";
import kotlin from "highlight.js/lib/languages/kotlin";
import swift from "highlight.js/lib/languages/swift";
import sql from "highlight.js/lib/languages/sql";
import json from "highlight.js/lib/languages/json";
import bash from "highlight.js/lib/languages/bash";
import csharp from "highlight.js/lib/languages/csharp";
import type { SolutionCode } from "../../lib/solutions/markdown";
import { copyText } from "../../lib/clipboard";

for (const [name, grammar] of Object.entries({ java, python, cpp, javascript, typescript, go, rust, kotlin, swift, sql, json, bash, csharp })) hljs.registerLanguage(name, grammar);
function syntax(language: string) {
  const name = language.toLowerCase();
  return ({ "c++": "cpp", c: "cpp", python3: "python", py: "python", js: "javascript", ts: "typescript", golang: "go", "c#": "csharp", sh: "bash" } as Record<string, string>)[name] ?? name;
}
function preferredIndex(codes: SolutionCode[], language: string) {
  return Math.max(0, codes.findIndex(code => syntax(code.language) === syntax(language)));
}

export function SolutionCodeBlock({ codes, preferredLanguage }: { codes: SolutionCode[]; preferredLanguage: string }) {
  const [selected, setSelected] = useState(() => preferredIndex(codes, preferredLanguage));
  const [copyState, setCopyState] = useState<"" | "copied" | "failed">("");
  const timer = useRef<ReturnType<typeof setTimeout> | undefined>(undefined);
  const copyVersion = useRef(0);
  const id = useId();
  useEffect(() => { copyVersion.current++; setSelected(preferredIndex(codes, preferredLanguage)); setCopyState(""); }, [codes, preferredLanguage]);
  useEffect(() => () => clearTimeout(timer.current), []);
  const code = codes[selected] ?? codes[0];
  const highlighted = useMemo(() => {
    const language = syntax(code.language);
    return hljs.getLanguage(language) ? hljs.highlight(code.text, { language, ignoreIllegals: true }).value : undefined;
  }, [code]);
  const choose = (index: number) => { copyVersion.current++; setSelected(index); setCopyState(""); clearTimeout(timer.current); };
  return <section className="solution-code" aria-label="题解代码">
    <div className="solution-code-toolbar">
      {codes.length > 1 ? <div className="solution-code-tabs" role="tablist" aria-label="题解代码语言"
        onKeyDown={event => {
          if (!["ArrowLeft", "ArrowRight", "Home", "End"].includes(event.key)) return;
          event.preventDefault();
          const next = event.key === "Home" ? 0 : event.key === "End" ? codes.length - 1
            : (selected + (event.key === "ArrowRight" ? 1 : -1) + codes.length) % codes.length;
          choose(next);
          event.currentTarget.querySelector<HTMLButtonElement>(`[data-code-tab="${next}"]`)?.focus();
        }}>
        {codes.map((item, index) => <button key={index} role="tab" data-code-tab={index}
          id={`${id}-tab-${index}`} aria-controls={`${id}-panel`} aria-selected={selected === index}
          tabIndex={selected === index ? 0 : -1} onClick={() => choose(index)}>{item.language}</button>)}
      </div> : <span className="solution-code-language">{code.language === "text" ? "代码" : code.language}</span>}
      <button className="icon-button solution-code-copy" aria-label={`复制 ${code.language} 代码`}
        data-tooltip={copyState === "copied" ? "已复制" : copyState === "failed" ? "复制失败，请手动选择" : "复制代码"}
        onClick={async () => {
          const version = ++copyVersion.current;
          try { await copyText(code.text); if (version !== copyVersion.current) return; setCopyState("copied"); }
          catch { if (version !== copyVersion.current) return; setCopyState("failed"); }
          clearTimeout(timer.current); timer.current = setTimeout(() => setCopyState(""), 1800);
        }}>{copyState === "copied" ? <Check size={13} /> : <Copy size={13} />}</button>
      <span className="sr-only" role="status">{copyState === "copied" ? "代码已复制" : copyState === "failed" ? "复制失败" : ""}</span>
    </div>
    <pre id={`${id}-panel`} role={codes.length > 1 ? "tabpanel" : undefined}
      aria-labelledby={codes.length > 1 ? `${id}-tab-${selected}` : undefined} tabIndex={0}>
      {highlighted === undefined ? <code>{code.text}</code> : <code className="hljs" dangerouslySetInnerHTML={{ __html: highlighted }} />}
    </pre>
  </section>;
}
