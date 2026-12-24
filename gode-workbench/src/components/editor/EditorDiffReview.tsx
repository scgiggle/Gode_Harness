import { useEffect, useRef, useState } from "react";
import * as monaco from "monaco-editor/esm/vs/editor/editor.api.js";
import { Check, Columns2, FileCode2, X } from "lucide-react";
import type { EditorProposal } from "../../lib/editor/types";
import "./editor-diff.css";
import { editorLanguage } from "../../lib/languages";

export function EditorDiffReview({ proposal, theme, fontSize, visible, onToggle, onAccept, onReject }: {
  proposal: EditorProposal; theme: "light" | "dark"; fontSize: number; visible: boolean;
  onToggle: () => void; onAccept: () => void; onReject: () => void;
}) {
  const container = useRef<HTMLDivElement>(null);
  const diff = useRef<monaco.editor.IStandaloneDiffEditor | null>(null);
  const [sideBySide, setSideBySide] = useState(true);
  const settings = useRef({ theme, fontSize, sideBySide }); settings.current = { theme, fontSize, sideBySide };
  useEffect(() => {
    let cleanup: (() => void) | undefined;
    const frame = requestAnimationFrame(() => {
      if (!container.current) return;
      const current = settings.current;
      const original = monaco.editor.createModel(proposal.base.content, editorLanguage(proposal.base.language));
      const modified = monaco.editor.createModel(proposal.content, editorLanguage(proposal.base.language));
      const instance = monaco.editor.createDiffEditor(container.current, {
        theme: current.theme === "dark" ? "gode-dark" : "gode-light", automaticLayout: true,
        readOnly: true, originalEditable: false, renderSideBySide: current.sideBySide,
        useInlineViewWhenSpaceIsLimited: true, renderSideBySideInlineBreakpoint: 760,
        fontFamily: '"Cascadia Code", "JetBrains Mono", Consolas, monospace',
        fontSize: current.fontSize, lineHeight: current.fontSize + 9, padding: { top: 12, bottom: 12 },
        minimap: { enabled: false }, scrollBeyondLastLine: false, renderOverviewRuler: false,
        scrollbar: { verticalScrollbarSize: 8, horizontalScrollbarSize: 8 },
        enableSplitViewResizing: true, diffWordWrap: "off", ariaLabel: "代码修改对比",
      });
      instance.setModel({ original, modified }); diff.current = instance;
      cleanup = () => { instance.dispose(); original.dispose(); modified.dispose(); diff.current = null; };
    });
    return () => { cancelAnimationFrame(frame); cleanup?.(); };
  }, [proposal]);
  useEffect(() => { diff.current?.updateOptions({ renderSideBySide: sideBySide, fontSize, lineHeight: fontSize + 9 }); }, [sideBySide, fontSize]);
  useEffect(() => { monaco.editor.setTheme(theme === "dark" ? "gode-dark" : "gode-light"); }, [theme]);
  return <>
    <div className="editor-review-bar" role="region" aria-label="待确认的代码修改">
      <div className="editor-review-title"><FileCode2 size={14} /><span title={proposal.summary}>{proposal.summary}</span></div>
      <button className="editor-review-toggle" onClick={onToggle}>{visible ? "查看原代码" : "查看修改"}</button>
      <button className="icon-button" aria-label={sideBySide ? "切换为行内对比" : "切换为并排对比"} data-tooltip={sideBySide ? "行内对比" : "并排对比"} onClick={() => { setSideBySide(v => !v); if (!visible) onToggle(); }}><Columns2 size={14} /></button>
      <button className="editor-review-reject" onClick={onReject}><X size={13} />拒绝</button>
      <button className="editor-review-accept" onClick={onAccept}><Check size={13} />接受修改</button>
    </div>
    <div className="editor-diff-review" hidden={!visible}>
      <div className="editor-diff-legend"><span><i className="diff-removed" />原代码</span><span><i className="diff-added" />建议代码</span><small>{proposal.base.title}</small></div>
      <div className="editor-diff-monaco" ref={container} />
    </div>
  </>;
}
