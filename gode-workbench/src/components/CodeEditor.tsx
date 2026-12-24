import { useEffect, useRef, useImperativeHandle } from "react";
import type { Ref } from "react";
import * as monaco from "monaco-editor/esm/vs/editor/editor.api.js";
import "monaco-editor/esm/vs/basic-languages/java/java.contribution.js";
import "monaco-editor/esm/vs/basic-languages/python/python.contribution.js";
import "monaco-editor/esm/vs/basic-languages/javascript/javascript.contribution.js";
import "monaco-editor/esm/vs/basic-languages/typescript/typescript.contribution.js";
import "monaco-editor/esm/vs/basic-languages/cpp/cpp.contribution.js";
import "monaco-editor/esm/vs/basic-languages/csharp/csharp.contribution.js";
import "monaco-editor/esm/vs/basic-languages/go/go.contribution.js";
import "monaco-editor/esm/vs/basic-languages/kotlin/kotlin.contribution.js";
import "monaco-editor/esm/vs/basic-languages/swift/swift.contribution.js";
import "monaco-editor/esm/vs/basic-languages/rust/rust.contribution.js";
import "monaco-editor/esm/vs/basic-languages/ruby/ruby.contribution.js";
import "monaco-editor/esm/vs/basic-languages/php/php.contribution.js";
import "monaco-editor/esm/vs/basic-languages/dart/dart.contribution.js";
import "monaco-editor/esm/vs/basic-languages/scala/scala.contribution.js";
import "monaco-editor/esm/vs/basic-languages/elixir/elixir.contribution.js";
import "monaco-editor/esm/vs/basic-languages/scheme/scheme.contribution.js";
import "monaco-editor/esm/vs/basic-languages/sql/sql.contribution.js";
import "monaco-editor/esm/vs/basic-languages/pgsql/pgsql.contribution.js";
import "monaco-editor/esm/vs/basic-languages/shell/shell.contribution.js";
import EditorWorker from "monaco-editor/esm/vs/editor/editor.worker.js?worker";
import type { Language } from "../data/problems";
import { editorLanguage } from "../lib/languages";

self.MonacoEnvironment = { getWorker: () => new EditorWorker() };

monaco.editor.defineTheme("gode-dark", {
  base: "vs-dark",
  inherit: true,
  rules: [
    { token: "comment", foreground: "93A4B5", fontStyle: "italic" },
    { token: "keyword", foreground: "C4A4EC" },
    { token: "string", foreground: "A7CFA0" },
    { token: "number", foreground: "E9B67A" },
    { token: "type.identifier", foreground: "7DCCCB" },
  ],
  colors: {
    "editor.background": "#1b1d23",
    "editor.foreground": "#e1e7f0",
    "editorLineNumber.foreground": "#8b98a9",
    "editorLineNumber.activeForeground": "#e0e6ef",
    "editor.lineHighlightBackground": "#23262e",
    "editorCursor.foreground": "#7ed9bc",
    "editor.selectionBackground": "#334a55",
    "editorIndentGuide.background1": "#2b2e37",
    "editorWidget.background": "#24272f",
    "editorWidget.border": "#373d48",
    "scrollbarSlider.background": "#59627333",
    "scrollbarSlider.hoverBackground": "#59627366",
    "editorOverviewRuler.border": "#1b1d23",
  },
});

monaco.editor.defineTheme("gode-light", {
  base: "vs",
  inherit: true,
  rules: [
    { token: "comment", foreground: "006B22" },
    { token: "keyword", foreground: "003BB3" },
    { token: "keyword.flow", foreground: "8A1BB0" },
    { token: "string", foreground: "971B1B" },
    { token: "number", foreground: "006F46" },
    { token: "type.identifier", foreground: "1F637B" },
  ],
  colors: {
    "editor.background": "#ffffff",
    "editor.foreground": "#20242B",
    "editorLineNumber.foreground": "#596372",
    "editorLineNumber.activeForeground": "#123F74",
    "editor.lineHighlightBackground": "#EFF3F9",
    "editor.lineHighlightBorder": "#D8E1ED",
    "editorCursor.foreground": "#000000",
    "editor.selectionBackground": "#ADD6FF",
    "editor.inactiveSelectionBackground": "#E5EBF1",
    "editor.selectionHighlightBackground": "#ADD6FF80",
    "editorIndentGuide.background1": "#CBD1D9",
    "editorIndentGuide.activeBackground1": "#7B8797",
    "editorWidget.background": "#F4F5F7",
    "editorWidget.border": "#C9CED6",
    "editorBracketHighlight.foreground1": "#0431FA",
    "editorBracketHighlight.foreground2": "#319331",
    "editorBracketHighlight.foreground3": "#7B3814",
    "editorOverviewRuler.border": "#C9CED6",
    "scrollbarSlider.background": "#78859666",
    "scrollbarSlider.hoverBackground": "#5B677780",
  },
});

export interface CodeEditorHandle {
  snapshot(): { documentKey: string; content: string; version: string };
  apply(expectedVersion: string, content: string): void;
}

interface Props {
  apiRef?: Ref<CodeEditorHandle>;
  value: string;
  documentKey: string;
  resetVersion: number;
  language: Language;
  theme: "dark" | "light";
  fontSize: number;
  readOnly?: boolean;
  onChange: (value: string) => void;
  onPosition: (line: number, column: number) => void;
}

export function CodeEditor({
  apiRef,
  value,
  documentKey,
  resetVersion,
  language,
  theme,
  fontSize,
  readOnly = false,
  onChange,
  onPosition,
}: Props) {
  const container = useRef<HTMLDivElement>(null);
  const editor = useRef<monaco.editor.IStandaloneCodeEditor | null>(null);
  const activeKey = useRef(documentKey);
  const documentEpoch = useRef(0);
  useImperativeHandle(apiRef, () => ({
    snapshot() {
      const instance = editor.current, model = instance?.getModel();
      if (!instance || !model) throw Object.assign(new Error("代码编辑器尚未就绪，请稍后重试。"), { code: "EDITOR_UNAVAILABLE" });
      return { documentKey: activeKey.current, content: model.getValue(), version: `${model.id}:${model.getVersionId()}:${documentEpoch.current}:${activeKey.current}` };
    },
    apply(expectedVersion, content) {
      const instance = editor.current, model = instance?.getModel();
      if (!instance || !model || instance.getOption(monaco.editor.EditorOption.readOnly)
          || `${model.id}:${model.getVersionId()}:${documentEpoch.current}:${activeKey.current}` !== expectedVersion)
        throw Object.assign(new Error("代码版本已变化，请重新生成修改建议。"), { code: "EDITOR_VERSION_CONFLICT" });
      instance.pushUndoStop();
      if (!instance.executeEdits("gode-agent", [{ range: model.getFullModelRange(), text: content }])) throw new Error("编辑器未能应用修改");
      instance.pushUndoStop();
    },
  }), []);
  const onChangeRef = useRef(onChange);
  const onPositionRef = useRef(onPosition);
  const settingsRef = useRef({ value, language, theme, fontSize, readOnly, documentKey });
  onChangeRef.current = onChange;
  onPositionRef.current = onPosition;
  settingsRef.current = { value, language, theme, fontSize, readOnly, documentKey };

  useEffect(() => {
    let cleanup: (() => void) | undefined;
    // StrictMode 会立即执行一次挂载、清理与重挂载。延迟到下一帧创建，
    // 避免为已清理的挂载启动 Monaco 的异步服务与 Worker。
    const frame = requestAnimationFrame(() => {
      if (!container.current) return;
      const initial = settingsRef.current;
      activeKey.current = initial.documentKey;
      const instance = monaco.editor.create(container.current, {
        value: initial.value,
        language: editorLanguage(initial.language),
        theme: initial.theme === "dark" ? "gode-dark" : "gode-light",
        automaticLayout: true,
        fontFamily: '"Cascadia Code", "JetBrains Mono", Consolas, monospace',
        fontSize: initial.fontSize,
        readOnly: initial.readOnly,
        lineHeight: initial.fontSize + 9,
        padding: { top: 18, bottom: 20 },
        minimap: { enabled: false },
        scrollBeyondLastLine: false,
        renderLineHighlight: "all",
        roundedSelection: true,
        tabSize: 4,
        smoothScrolling: true,
        contextmenu: true,
        fixedOverflowWidgets: true,
        bracketPairColorization: { enabled: true },
        overviewRulerLanes: 0,
        hideCursorInOverviewRuler: true,
        lineNumbersMinChars: 4,
        scrollbar: { verticalScrollbarSize: 8, horizontalScrollbarSize: 8 },
        ariaLabel: "代码编辑器",
      });
      editor.current = instance;
      const changes = instance.onDidChangeModelContent(() =>
        onChangeRef.current(instance.getValue()),
      );
      const cursor = instance.onDidChangeCursorPosition((e) =>
        onPositionRef.current(e.position.lineNumber, e.position.column),
      );
      cleanup = () => {
        changes.dispose();
        cursor.dispose();
        const model = instance.getModel();
        instance.dispose();
        model?.dispose();
        editor.current = null;
      };
    });
    return () => {
      cancelAnimationFrame(frame);
      cleanup?.();
    };
  }, []);

  useEffect(() => {
    const instance = editor.current;
    if (!instance) return;
    // 用户输入由 Monaco 自己维护；React 保存的快照只用于切题和显式重置。
    // 每次按键都反向 setValue 会在较慢的开发渲染中覆盖新输入并重置光标。
    const next = settingsRef.current;
    if (instance.getValue() !== next.value) instance.setValue(next.value);
    if (instance.getModel())
      monaco.editor.setModelLanguage(instance.getModel()!, editorLanguage(next.language));
    activeKey.current = documentKey;
    documentEpoch.current++;
  }, [documentKey, resetVersion]);

  useEffect(() => {
    monaco.editor.setTheme(theme === "dark" ? "gode-dark" : "gode-light");
  }, [theme]);
  useEffect(() => {
    editor.current?.updateOptions({ fontSize, lineHeight: fontSize + 9 });
  }, [fontSize]);
  useEffect(() => {
    editor.current?.updateOptions({ readOnly });
  }, [readOnly]);

  return <div className="monaco-container" ref={container} />;
}
