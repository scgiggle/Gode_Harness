import { useEffect, useMemo, useRef, useState } from "react";
import type { CSSProperties } from "react";
import {
  BookOpen,
  BookOpenCheck,
  Brain,
  Check,
  CheckCheck,
  CircleAlert,
  ChevronDown,
  Code2,
  Command,
  Compass,
  ExternalLink,
  Hash,
  History,
  Info,
  LayoutPanelLeft,
  PanelLeftClose,
  PanelRightClose,
  RotateCcw,
  Search,
  ScrollText,
  Settings2,
  Sparkles,
  Terminal,
  UserRound,
  Upload,
  LoaderCircle,
  X,
} from "lucide-react";
import { ChatPanel } from "./components/ChatPanel";
import { PluginSlot } from "./components/plugins/PluginSlot";
import { PluginManager } from "./components/plugins/PluginManager";
import { PluginIcon } from "./components/plugins/PluginIcon";
import { SkillLibrary } from "./components/skills/SkillLibrary";
import type { SkillDraftRequest } from "./lib/skills/types";
import {
  PluginEditorTabs,
  PluginEditorPanels,
} from "./components/plugins/PluginEditorTabs";
import { PluginFloatingWindows } from "./components/plugins/PluginFloatingWindows";
import { useWorkbenchPlugins } from "./lib/plugins/WorkbenchPluginProvider";
import { CodeEditor } from "./components/CodeEditor";
import type { CodeEditorHandle } from "./components/CodeEditor";
import { EditorDiffReview } from "./components/editor/EditorDiffReview";
import { useEditorTools } from "./lib/editor/useEditorTools";
import type { EditorSnapshot } from "./lib/editor/types";
import { CatalogExplorer } from "./components/CatalogExplorer";
import type { CatalogMode } from "./components/CatalogExplorer";
import { LeetcodeAccountPanel } from "./components/LeetcodeAccountPanel";
import { Modal } from "./components/Modal";
import { ModelSettingsPanel } from "./components/settings/ModelSettingsPanel";
import { ProblemPanel } from "./components/ProblemPanel";
import { ResizeHandle } from "./components/ResizeHandle";
import { Select } from "./components/Select";
import { difficultyClass } from "./data/problems";
import type { Language, ProblemId } from "./data/problems";
import { availableLanguages, isLanguageSlug, languageFileName, languageLabel, migrateLegacyPythonCodes, selectLanguage } from "./lib/languages";
import { readStored, writeStored } from "./lib/storage";
import { useProblemCatalog } from "./lib/useProblemCatalog";
import { useLeetcodeAccount } from "./lib/useLeetcodeAccount";
import { useLeetcodeFavorites } from "./lib/useLeetcodeFavorites";
import { useLeetcodeSubmission } from "./lib/useLeetcodeSubmission";
import { SubmissionResult } from "./components/SubmissionResult";
import { TestCasesPanel } from "./components/TestCasesPanel";
import { SubmissionHistory } from "./components/SubmissionHistory";
import { SolutionArticle } from "./components/SolutionArticle";
import { MistakeBookPanel } from "./components/learning/MistakeBookPanel";
import { LearningSidebarPanel } from "./components/learning/LearningSidebarPanel";
import { AutomaticReviewStatus } from "./components/learning/AutomaticReviewStatus";
import { useAutomaticReview } from "./lib/learning/useAutomaticReview";
import type { ReviewDraftRequest } from "./lib/learning/types";
import "./components/learning/learning-coach.css";
import type { ProblemSolution } from "./lib/useProblemSolutions";

export default function App() {
  const { activeEditorTab, activateCode } = useWorkbenchPlugins();
  const isDesktop = Boolean(window.godeDesktop);
  const [selected, setSelected] = useState<ProblemId | null>(null);
  const catalog = useProblemCatalog(selected);
  const account = useLeetcodeAccount();
  const favorites = useLeetcodeFavorites(account.user?.slug, account.verified);
  const accountScope = `${account.user?.slug ?? "anonymous"}:${account.verified}`;
  const [readingSolution, setReadingSolution] = useState<ProblemSolution>();
  const [readingActive, setReadingActive] = useState(false);
  const solutionVisible = readingActive && activeEditorTab === "code";
  useEffect(() => { setReadingSolution(undefined); setReadingActive(false); }, [accountScope]);
  const submission = useLeetcodeSubmission(account.user?.slug);
  const officialProgress = useMemo(
    () => new Map(account.progress.map((p) => [p.slug, p.status])),
    [account.progress],
  );
  const { problems, problem } = catalog;
  const learningOwner = account.verified && account.user ? `leetcode:${account.user.slug}` : "local";
  const automaticReviews = useAutomaticReview(learningOwner, submission.entries, problems);
  const [reviewRequest, setReviewRequest] = useState<ReviewDraftRequest | null>(null);
  useEffect(() => { setReviewRequest(null); }, [learningOwner]);
  const [preferredLanguage, setPreferredLanguage] = useState<Language>(() => {
    const stored = readStored("editor.language", "java");
    return isLanguageSlug(stored) ? stored : "java";
  });
  const languageOptions = useMemo(() => problem ? availableLanguages(problem.templates, problem.languages) : [], [problem]);
  const language = selectLanguage(languageOptions, preferredLanguage);
  const [theme, setTheme] = useState<"dark" | "light">(() =>
    readStored("appearance.theme", "light"),
  );
  const [fontSize, setFontSize] = useState(() =>
    readStored("appearance.editorFontSize", 12),
  );
  const [codes, setCodes] = useState<Record<string, string>>(() =>
    readStored<Record<string, string>>("codes.v2", migrateLegacyPythonCodes(readStored("codes", {}))),
  );
  const [editorResetVersion, setEditorResetVersion] = useState(0);
  const codeEditor = useRef<CodeEditorHandle>(null);
  const codesRef = useRef(codes); codesRef.current = codes;
  const [notes, setNotes] = useState<Record<string, string>>(() =>
    readStored("notes", {}),
  );
  const [localBookmarks, setLocalBookmarks] = useState<ProblemId[]>(() =>
    readStored("bookmarks", []),
  );
  const [solved, setSolved] = useState<ProblemId[]>(() =>
    readStored("solved", []),
  );
  const cloudBookmarks = useMemo(() => new Set(favorites.slugs), [favorites.slugs]);
  const bookmarks = useMemo(() => account.user
    ? problems.filter(item => cloudBookmarks.has(item.slug)).map(item => item.id)
    : localBookmarks, [account.user, problems, cloudBookmarks, localBookmarks]);
  const [storageOK, setStorageOK] = useState(true);
  const [explorerOpen, setExplorerOpen] = useState(
    () => window.matchMedia("(min-width: 881px)").matches,
  );
  const [chatOpen, setChatOpen] = useState(
    () => window.matchMedia("(min-width: 681px)").matches,
  );
  const [sidebarWidth, setSidebarWidth] = useState(272);
  const [chatWidth, setChatWidth] = useState(382);
  const [mode, setMode] = useState<CatalogMode>("all");
  const [sidebarView, setSidebarView] = useState<"list" | "detail" | "plugins" | "mistakes" | "skills" | "recommend" | "memories">(
    "list",
  );
  const [bottomTab, setBottomTab] = useState<
    "cases" | "result" | "submission" | "history"
  >("cases");
  const [bottomOpen, setBottomOpen] = useState(true);
  const [bottomHeight, setBottomHeight] = useState(128);
  const [editorSplitHeight, setEditorSplitHeight] = useState(500);
  const editorSplit = useRef<HTMLDivElement>(null);
  // Leave 200px for the editor, 36px for the test header, and an 8px drag gap.
  const maxBottomHeight = Math.max(96, editorSplitHeight - 244);
  const visibleBottomHeight = Math.min(bottomHeight, maxBottomHeight);
  const [caseIndex, setCaseIndex] = useState(0);
  const [hintRequest, setHintRequest] = useState(0);
  const [skillRequest, setSkillRequest] = useState<SkillDraftRequest | null>(null);
  const [position, setPosition] = useState({ line: 1, column: 1 });
  const [modal, setModal] = useState<
    "settings" | "search" | "help" | "account" | null
  >(null);
  const [commandQuery, setCommandQuery] = useState("");
  const [toast, setToast] = useState("");
  const [toastTone, setToastTone] = useState<"info" | "success" | "error">("info");
  const toastTimeout = useRef<ReturnType<typeof setTimeout> | undefined>(
    undefined,
  );
  const codeKey = problem ? `${problem.id}.${language}` : "";
  const template = problem && Object.hasOwn(problem.templates, language) ? problem.templates[language] : "";
  const code = problem ? codes[codeKey] ?? template : "";
  const editable = Boolean(
    problem && (!problem.detailState || problem.detailState === "ready") &&
    languageOptions.some(option => option.value === language),
  );
  function editorSnapshot(): EditorSnapshot {
    const snapshot = codeEditor.current?.snapshot();
    if (!problem || !snapshot || snapshot.documentKey !== `${codeKey}:${problem.detailState ?? "ready"}`)
      throw Object.assign(new Error("编辑器正在切换文档，请稍后重新读取。"), { code: "EDITOR_UNAVAILABLE" });
    return { status: "read", documentId: codeKey, baseVersion: snapshot.version, problemSlug: problem.slug,
      title: problem.title, language, content: snapshot.content, editable };
  }
  const editorTools = useEditorTools({
    snapshot: editorSnapshot,
    apply(base, content) {
      const current = editorSnapshot();
      if (!current.editable || current.documentId !== base.documentId || current.baseVersion !== base.baseVersion || current.content !== base.content)
        throw Object.assign(new Error("代码、题目或语言已变化，未应用旧建议。请重新生成。"), { code: "EDITOR_VERSION_CONFLICT" });
      const previous = codesRef.current;
      const next = { ...previous, [codeKey]: content };
      if (!writeStored("codes.v2", next)) {
        setStorageOK(false);
        throw Object.assign(new Error("本地保存失败，未应用修改。请检查磁盘空间。"), { code: "EDITOR_STORAGE_FAILED" });
      }
      try { codeEditor.current!.apply(base.baseVersion, content); }
      catch (failure) { writeStored("codes.v2", previous); throw failure; }
      codesRef.current = next; setCodes(next); setStorageOK(true);
      return editorSnapshot();
    },
    showEditor() { activateCode(); setReadingActive(false); },
    notify,
  });
  const searchResults = problems.filter((p) =>
    `${p.id} ${p.title} ${p.english} ${p.tags.join(" ")}`
      .toLowerCase()
      .includes(commandQuery.trim().toLowerCase()),
  );
  const activeIndex = problems.findIndex((p) => p.id === problem?.id);

  function notify(text: string, tone: "info" | "success" | "error" = "info") {
    clearTimeout(toastTimeout.current);
    setToastTone(tone);
    setToast(text);
    toastTimeout.current = setTimeout(() => setToast(""), 3200);
  }
  function selectProblem(id: ProblemId) {
    setReadingActive(false);
    activateCode();
    setSelected(id);
    setCaseIndex(0);
    setSidebarView("detail");
    setExplorerOpen(true);
    setCommandQuery("");
    setModal(null);
  }
  function persistCode() {
    const ok = writeStored("codes", codes);
    setStorageOK(ok);
    return ok;
  }
  function openProblemSlug(slug: string) {
    const target = problems.find(item => item.slug === slug);
    if (target) selectProblem(target.id);
    else notify("当前题库中未找到该题，请先同步题库");
  }
  function getProblemState(slug: string) {
    const item = problems.find(p => p.slug === slug);
    return {
      officialStatus: officialProgress.get(slug),
      bookmarked: account.user ? cloudBookmarks.has(slug) : Boolean(item && bookmarks.includes(item.id)),
      solved: Boolean(item && solved.includes(item.id)),
      paidOnly: item?.paidOnly,
    };
  }
  function hint() {
    setChatOpen(true);
    setHintRequest((n) => n + 1);
  }
  function run() {
    executeCode("run");
  }
  function submit() {
    executeCode("submit");
  }
  function executeCode(kind: "run" | "submit") {
    if (!problem) {
      notify("请先选择题目");
      return;
    }
    setReadingActive(false);
    activateCode();
    setBottomOpen(true);
    setBottomTab(kind === "run" ? "result" : "submission");
    if (!account.user || !account.verified) {
      setModal("account");
      return;
    }
    if (!editable || !code?.trim()) {
      notify("请先加载题目并填写代码");
      return;
    }
    if (kind === "run") {
      if (!problem.examples.length) {
        setBottomTab("cases");
        notify("此题暂无可运行的测试用例，请先加载题目详情");
        return;
      }
      const selectedCase = problem.examples[caseIndex] ? caseIndex : 0;
      void submission.run(problem.slug, language, code, selectedCase);
    }
    else void submission.submit(problem.slug, language, code, problem);
  }
  function toggleList(
    setter: (value: ProblemId[]) => void,
    list: ProblemId[],
    id: ProblemId,
  ) {
    setter(list.includes(id) ? list.filter((x) => x !== id) : [...list, id]);
  }

  useEffect(() => {
    setStorageOK(writeStored("codes.v2", codes));
  }, [codes]);
  useEffect(() => { writeStored("editor.language", preferredLanguage); }, [preferredLanguage]);
  useEffect(() => {
    writeStored("notes", notes);
  }, [notes]);
  useEffect(() => {
    writeStored("bookmarks", localBookmarks);
  }, [localBookmarks]);
  useEffect(() => {
    writeStored("solved", solved);
  }, [solved]);
  useEffect(() => {
    if (!account.user && (mode === "accepted" || mode === "attempted"))
      setMode("all");
  }, [account.user, mode]);
  useEffect(() => {
    document.documentElement.dataset.theme = theme;
    document.documentElement.dataset.platform = window.godeDesktop?.platform ?? "web";
    document.documentElement.classList.toggle(
      "desktop",
      Boolean(window.godeDesktop),
    );
    window.godeDesktop?.setTheme(theme);
    writeStored("appearance.theme", theme);
  }, [theme]);
  useEffect(() => {
    writeStored("appearance.editorFontSize", fontSize);
  }, [fontSize]);
  useEffect(() => {
    // Apply the smaller default once, keeping other saved sizes and future choices.
    if (readStored("appearance.editorTypographyRevision", 0) < 3) {
      setFontSize((size) => (size >= 13 && size <= 15 ? 12 : size));
      writeStored("appearance.editorTypographyRevision", 3);
    }
  }, []);
  useEffect(() => () => clearTimeout(toastTimeout.current), []);
  useEffect(() => {
    const container = editorSplit.current;
    if (!container) return;
    const observer = new ResizeObserver(() => {
      setEditorSplitHeight(container.clientHeight);
    });
    observer.observe(container);
    return () => observer.disconnect();
  }, []);
  useEffect(() => {
    function onKey(event: KeyboardEvent) {
      if (event.ctrlKey || event.metaKey) {
        if (event.key.toLowerCase() === "k") {
          event.preventDefault();
          setModal((old) => (old === "search" ? null : "search"));
        }
        if (event.key.toLowerCase() === "s") {
          event.preventDefault();
          notify(
            persistCode() ? "代码已保存到本机" : "保存失败：本地存储不可用",
          );
        }
        if (event.key.toLowerCase() === "b") {
          event.preventDefault();
          setExplorerOpen((open) => !open);
        }
        if (event.key.toLowerCase() === "j") {
          event.preventDefault();
          setBottomOpen((open) => !open);
        }
        if (event.key === "Enter") {
          event.preventDefault();
          run();
        }
      }
    }
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  });

  const style = {
    "--sidebar-width": `${sidebarWidth}px`,
    "--chat-width": `${chatWidth}px`,
  } as CSSProperties;
  return (
    <div
      className={`app-shell ${explorerOpen ? "" : "explorer-hidden"} ${chatOpen ? "" : "chat-hidden"}`}
      style={style}
    >
      <header className="titlebar">
        <div className="brand">
          <span className="brand-mark">
            <Code2 size={21} strokeWidth={2.3} />
          </span>
          <strong>
            gode<span>harness</span>
          </strong>
        </div>
        <button className="command-search" onClick={() => setModal("search")}>
          <Search size={13} />
          <span>搜索题目</span>
          <kbd>Ctrl K</kbd>
        </button>
        <div className="titlebar-actions">
          <button
            className={`icon-button ${explorerOpen ? "toggled" : ""}`}
            data-tooltip="切换题目面板 (Ctrl+B)"
            aria-label="切换题目面板 (Ctrl+B)"
            onClick={() => setExplorerOpen((open) => !open)}
          >
            <LayoutPanelLeft size={17} />
          </button>
          <button
            className={`icon-button ${chatOpen ? "toggled" : ""}`}
            data-tooltip="切换 AI 面板"
            aria-label="切换 AI 面板"
            onClick={() => setChatOpen((open) => !open)}
          >
            <PanelRightClose size={17} />
          </button>
        </div>
      </header>
      <div className="workbench">
        <nav className="activity-bar" aria-label="工作台导航">
          <div className="activity-top">
            <button
              className={
                explorerOpen && (sidebarView === "list" || sidebarView === "detail")
                  ? "activity-button active"
                  : "activity-button"
              }
              data-tooltip="题目资源管理器"
              aria-label="题目资源管理器"
              aria-pressed={explorerOpen && (sidebarView === "list" || sidebarView === "detail")}
              onClick={() => {
                setExplorerOpen(true);
                setMode("all");
                setSidebarView("list");
              }}
            >
              <BookOpen size={21} />
            </button>
            <button className={`activity-button ${explorerOpen && sidebarView === "mistakes" ? "active" : ""}`}
              data-tooltip="错题本" aria-label="错题本" aria-pressed={explorerOpen && sidebarView === "mistakes"}
              onClick={() => { setExplorerOpen(true); setSidebarView("mistakes"); }}><BookOpenCheck size={22} /></button>
            <button className={`activity-button ${explorerOpen && sidebarView === "recommend" ? "active" : ""}`}
              data-tooltip="官方相似题" aria-label="官方相似题" aria-pressed={explorerOpen && sidebarView === "recommend"}
              onClick={() => { setExplorerOpen(true); setSidebarView("recommend"); }}><Compass size={22} /></button>
            <button className={`activity-button ${explorerOpen && sidebarView === "memories" ? "active" : ""}`}
              data-tooltip="学习记忆" aria-label="学习记忆" aria-pressed={explorerOpen && sidebarView === "memories"}
              onClick={() => { setExplorerOpen(true); setSidebarView("memories"); }}><Brain size={22} /></button>
            <button
              className={`activity-button ${explorerOpen && sidebarView === "plugins" ? "active" : ""}`}
              data-tooltip="插件库"
              aria-label="插件库"
              aria-pressed={explorerOpen && sidebarView === "plugins"}
              onClick={() => {
                setExplorerOpen(true);
                setSidebarView("plugins");
              }}
            >
              <PluginIcon size={23} />
            </button>
            <button className={`activity-button ${explorerOpen && sidebarView === "skills" ? "active" : ""}`}
              data-tooltip="Skill 库" aria-label="Skill 库" aria-pressed={explorerOpen && sidebarView === "skills"}
              onClick={() => { setExplorerOpen(true); setSidebarView("skills"); }}><ScrollText size={22} /></button>
            <div className="activity-separator" />
            <button
              className={`activity-button ${chatOpen ? "chat-active" : ""}`}
              data-tooltip="Gode AI 助手"
              aria-label="Gode AI 助手"
              onClick={() => setChatOpen((open) => !open)}
            >
              <Sparkles size={21} />
            </button>
          </div>
          <div className="activity-bottom">
            <button
              className="activity-button activity-account"
              data-tooltip={
                account.user
                  ? `力扣 · ${account.user.username}`
                  : "连接力扣账号"
              }
              aria-label="力扣账号"
              onClick={() => setModal("account")}
            >
              <UserRound size={21} />
            </button>
            <button
              className="activity-button"
              data-tooltip="工作台设置"
              aria-label="工作台设置"
              onClick={() => setModal("settings")}
            >
              <Settings2 size={21} />
            </button>
          </div>
        </nav>
        {explorerOpen && (
          <>
            <div className={`problem-sidebar showing-${sidebarView}`}>
              <div
                className="problem-list-view"
                hidden={sidebarView !== "list"}
              >
                <CatalogExplorer
                  active={sidebarView === "list"}
                  selected={problem?.id ?? null}
                  onSelect={selectProblem}
                  bookmarks={bookmarks}
                  solved={solved}
                  officialProgress={officialProgress}
                  accountConnected={Boolean(account.user)}
                  mode={mode}
                  onMode={next => { setMode(next); if (next === "bookmarks") void favorites.refresh(); }}
                  problems={problems}
                  ready={catalog.ready}
                  status={catalog.status}
                  error={mode === "bookmarks" ? favorites.error : catalog.error}
                  syncing={mode === "bookmarks" && Boolean(account.user) ? favorites.loading || favorites.saving : undefined}
                  syncLabel={mode === "bookmarks" && account.user ? "同步力扣收藏" : "同步题库"}
                  onSync={() => { if (mode === "bookmarks" && account.user) void favorites.refresh(); else void catalog.sync(); }}
                />
              </div>
              {sidebarView === "plugins" && <PluginManager variant="sidebar" />}
              {sidebarView === "skills" && <SkillLibrary onUse={name => {
                setChatOpen(true); setSkillRequest({ id: Date.now(), name });
              }} />}
              {sidebarView === "mistakes" && <MistakeBookPanel key={accountScope}
                draftRequest={reviewRequest} onDraftConsumed={() => setReviewRequest(null)}
                owner={account.verified && account.user ? `leetcode:${account.user.slug}` : "local"}
                problem={problem} code={code} language={language} submission={problem ? submission.entry(problem.slug) : undefined}
                onOpenProblem={openProblemSlug} />}
              {(sidebarView === "recommend" || sidebarView === "memories") && <LearningSidebarPanel
                key={`${accountScope}:${sidebarView}`} owner={learningOwner} view={sidebarView} problem={problem}
                getProblemState={getProblemState} onOpenProblem={openProblemSlug} />}
              {sidebarView === "detail" && problem && (
                <ProblemPanel
                  key={problem.id}
                  problem={problem}
                  index={activeIndex}
                  total={problems.length}
                  bookmarked={bookmarks.includes(problem.id)}
                  bookmarkBusy={Boolean(account.user) && (favorites.loading || favorites.saving)}
                  bookmarkError={account.user ? favorites.error : undefined}
                  solved={solved.includes(problem.id)}
                  officialStatus={officialProgress.get(problem.slug)}
                  note={notes[problem.id] ?? ""}
                  onBack={() => setSidebarView("list")}
                  onPrevious={() => selectProblem(problems[activeIndex - 1].id)}
                  onNext={() => selectProblem(problems[activeIndex + 1].id)}
                  onBookmark={async () => {
                    if (!account.user) { toggleList(setLocalBookmarks, localBookmarks, problem.id); return; }
                    if (!account.verified) { notify("请先确认力扣登录状态"); setModal("account"); return; }
                    const message = await favorites.setFavorite(problem.slug, !cloudBookmarks.has(problem.slug));
                    if (message) notify(message);
                  }}
                  onSolved={() => toggleList(setSolved, solved, problem.id)}
                  onHint={hint}
                  onRetry={catalog.retryDetail}
                  accountScope={accountScope}
                  accountSlug={account.verified ? account.user?.slug : undefined}
                  onLogin={() => setModal("account")}
                  selectedSolution={readingSolution?.problemSlug === problem.slug ? readingSolution.slug : undefined}
                  onOpenSolution={(solution) => {
                    activateCode(); setReadingSolution(solution); setReadingActive(true);
                  }}
                  onNote={(note) =>
                    setNotes((old) => ({ ...old, [problem.id]: note }))
                  }
                />
              )}
            </div>
            <ResizeHandle
              label={
                sidebarView === "plugins"
                  ? "调整插件库宽度"
                  : sidebarView === "skills" ? "调整 Skill 库宽度"
                  : sidebarView === "recommend" ? "调整相似题面板宽度"
                  : sidebarView === "memories" ? "调整学习记忆面板宽度"
                  : sidebarView === "mistakes" ? "调整错题本宽度"
                  : "调整题目面板宽度"
              }
              value={sidebarWidth}
              min={240}
              max={370}
              onChange={setSidebarWidth}
            />
          </>
        )}
        <main className="main-pane">
          <PluginEditorTabs
            fileName={problem ? languageFileName(language) : "编辑器"}
            problemLabel={problem ? `${problem.id}. ${problem.title}` : ""}
            onSearch={() => setModal("search")}
            onSelectTab={() => setReadingActive(false)}
            readingTab={readingSolution ? {
              title: readingSolution.title, active: solutionVisible,
              onActivate: () => { activateCode(); setReadingActive(true); },
              onClose: () => { setReadingSolution(undefined); setReadingActive(false); activateCode(); },
            } : undefined}
          />
          <div
            className="code-workspace"
            id="workbench-code-panel"
            role="tabpanel"
            aria-labelledby="workbench-code-tab"
            hidden={activeEditorTab !== "code" || solutionVisible}
          >
            <div
              className="editor-test-split"
              ref={editorSplit}
              style={
                {
                  "--test-content-height": `${visibleBottomHeight}px`,
                } as CSSProperties
              }
            >
              <section className="editor-pane" aria-label="代码编辑区">
                {problem ? <>
                <div className="editor-toolbar">
                  <span className="file-saved">
                    {editable && <Check size={11} />}
                    {!editable
                      ? problem.detailState === "loading"
                        ? "加载中"
                        : "只读"
                      : storageOK
                        ? "已保存"
                        : "保存失败"}
                  </span>
                  <div className="toolbar-spacer" />
                  <Select
                    label="编程语言"
                    className="language-select"
                    value={language}
                    disabled={!languageOptions.length}
                    onChange={setPreferredLanguage}
                    options={languageOptions.length ? languageOptions : [{ value: language, label: problem.detailState === "loading" ? "加载中…" : "暂无语言" }]}
                  />
                  <span className="toolbar-divider" />
                  <button
                    className="icon-button editor-submit"
                    data-tooltip="提交到力扣（产生真实提交记录）"
                    aria-label="提交到力扣"
                    disabled={!isDesktop || !editable || submission.busy}
                    onClick={submit}
                  >
                    {submission.busy && submission.activeKind === "submit" ? (
                      <LoaderCircle size={14} className="submission-spinner" />
                    ) : (
                      <Upload size={14} strokeWidth={1.8} />
                    )}
                  </button>
                  <button
                    className="icon-button"
                    data-tooltip="重置当前代码"
                    aria-label="重置当前代码"
                    disabled={!editable}
                    onClick={() => {
                      if (
                        window.confirm(
                          "将当前题目、当前语言的代码恢复为初始模板？",
                        )
                      ) {
                        setCodes((old) => ({
                          ...old,
                          [codeKey]: template,
                        }));
                        setEditorResetVersion((version) => version + 1);
                        notify("代码已恢复为初始模板");
                      }
                    }}
                  >
                    <RotateCcw size={14} />
                  </button>
                  <button
                    className="icon-button"
                    data-tooltip={
                      explorerOpen ? "隐藏题目面板，专注编码" : "显示题目详情"
                    }
                    aria-label={
                      explorerOpen ? "隐藏题目面板，专注编码" : "显示题目详情"
                    }
                    onClick={() => {
                      if (!explorerOpen) setSidebarView(problem ? "detail" : "list");
                      setExplorerOpen((open) => !open);
                    }}
                  >
                    {explorerOpen ? (
                      <PanelLeftClose size={14} />
                    ) : (
                      <BookOpen size={14} />
                    )}
                  </button>
                </div>
                {!editable && (
                  <div className="editor-availability">
                    {problem.detailState === "loading"
                      ? "正在加载代码模板…"
                      : problem.detailState === "error"
                        ? "题目详情加载失败，请在左侧重试。"
                        : `此题暂无可用的 ${languageLabel(language)} 模板，可在力扣查看对应语言。`}
                  </div>
                )}
                {editorTools.proposal && <EditorDiffReview proposal={editorTools.proposal} theme={theme} fontSize={fontSize}
                  visible={editorTools.showDiff} onToggle={() => editorTools.setShowDiff(v => !v)} onAccept={editorTools.accept} onReject={editorTools.reject} />}
                <div className="editor-live" hidden={!!editorTools.proposal && editorTools.showDiff}>
                <CodeEditor
                  apiRef={codeEditor}
                  value={code}
                  documentKey={`${codeKey}:${problem.detailState ?? "ready"}`}
                  resetVersion={editorResetVersion}
                  language={language}
                  theme={theme}
                  fontSize={fontSize}
                  readOnly={!editable}
                  onChange={(value) => {
                    if (!editable || codesRef.current[codeKey] === value) return;
                    const next = { ...codesRef.current, [codeKey]: value };
                    codesRef.current = next; setCodes(next);
                  }}
                  onPosition={(line, column) => setPosition({ line, column })}
                />
                </div>
                </> : <div className="editor-empty-state"><Code2 size={30} strokeWidth={1.2} /><p>尚未选择题目</p></div>}
              </section>
              {bottomOpen && (
                <ResizeHandle
                  label="调整测试面板高度"
                  orientation="horizontal"
                  value={visibleBottomHeight}
                  min={96}
                  max={maxBottomHeight}
                  reverse
                  onChange={setBottomHeight}
                />
              )}
              <section
                className={`test-panel ${bottomOpen ? "expanded" : ""}`}
                aria-label="测试面板"
              >
                <div className="test-toolbar">
                  <div className="test-tabs">
                    <button
                      className={
                        bottomTab === "cases" && bottomOpen ? "active" : ""
                      }
                      onClick={() => {
                        setBottomOpen(true);
                        setBottomTab("cases");
                      }}
                    >
                      <Terminal size={13} />
                      测试用例
                    </button>
                    <button
                      className={
                        bottomTab === "result" && bottomOpen ? "active" : ""
                      }
                      onClick={() => {
                        setBottomOpen(true);
                        setBottomTab("result");
                      }}
                    >
                      <CheckCheck size={14} />
                      测试结果
                    </button>
                    <button
                      className={
                        bottomTab === "submission" && bottomOpen ? "active" : ""
                      }
                      onClick={() => {
                        setBottomOpen(true);
                        setBottomTab("submission");
                      }}
                    >
                      <Upload size={13} />
                      提交结果
                    </button>
                    <button
                      className={bottomTab === "history" && bottomOpen ? "active" : ""}
                      onClick={() => {
                        setBottomOpen(true);
                        setBottomTab("history");
                      }}
                    >
                      <History size={13} />
                      提交记录
                    </button>
                  </div>
                  <button
                    className="icon-button"
                    data-tooltip={bottomOpen ? "收起测试面板" : "展开测试面板"}
                    aria-label={bottomOpen ? "收起测试面板" : "展开测试面板"}
                    onClick={() => setBottomOpen((old) => !old)}
                  >
                    {bottomOpen ? (
                      <ChevronDown size={14} />
                    ) : (
                      <Terminal size={14} />
                    )}
                  </button>
                </div>
                {bottomOpen && (
                  <div className="test-content">
                    {problem ? <>
                    {bottomTab === "cases" && <TestCasesPanel problem={problem} caseIndex={caseIndex}
                      onSelect={setCaseIndex} onRun={run} disabled={!isDesktop || !editable || submission.busy}
                      running={submission.busy && submission.activeKind === "run"} />}
                    {bottomTab === "submission" && (
                      <SubmissionResult
                        state={submission.entry(problem.slug)}
                        slug={problem.slug}
                        busy={submission.busy}
                        signedIn={Boolean(account.user && account.verified)}
                        onSubmit={submit}
                        onResume={() => void submission.resume(problem.slug)}
                        onRefreshStatistics={() =>
                          void submission.refreshStatistics(problem.slug)
                        }
                        review={<AutomaticReviewStatus review={automaticReviews.get(problem.slug)} onRetry={() => automaticReviews.retry(problem.slug)}
                          onOpen={draft => { setReviewRequest({ id: crypto.randomUUID(), owner: learningOwner, draft }); setExplorerOpen(true); setSidebarView("mistakes"); }} />}
                        onLogin={() => setModal("account")}
                      />
                    )}
                    {bottomTab === "result" && (
                      <SubmissionResult
                        kind="run"
                        state={submission.entry(problem.slug, "run")}
                        slug={problem.slug}
                        busy={submission.busy}
                        signedIn={Boolean(account.user && account.verified)}
                        onSubmit={() => { setBottomOpen(true); setBottomTab("cases"); }}
                        onResume={() =>
                          void submission.resume(problem.slug, "run")
                        }
                        onLogin={() => setModal("account")}
                      />
                    )}
                    {bottomTab === "history" && (
                      <SubmissionHistory
                        key={`${account.user?.slug ?? "anonymous"}:${account.verified}:${problem.slug}`}
                        accountSlug={account.verified ? account.user?.slug : undefined}
                        slug={problem.slug}
                        onLogin={() => setModal("account")}
                      />
                    )}
                    </> : <div className="catalog-detail-notice">暂无题目</div>}
                  </div>
                )}
              </section>
            </div>
            <PluginSlot slot="editor.footer" />
          </div>
          {readingSolution && <section className="solution-reader-panel" id="workbench-solution-panel"
            role="tabpanel" aria-labelledby="workbench-solution-tab" hidden={!solutionVisible}>
            <SolutionArticle key={`${accountScope}:${readingSolution.problemSlug}:${readingSolution.slug}`} solution={readingSolution} preferredLanguage={language} active={solutionVisible} />
          </section>}
          <PluginEditorPanels />
        </main>
        {chatOpen && (
          <>
            <ResizeHandle
              label="调整对话面板宽度"
              value={chatWidth}
              min={300}
              max={540}
              reverse
              onChange={setChatWidth}
            />
            <ChatPanel
              owner={learningOwner}
              problem={problem}
              code={code}
              language={language}
              onClose={() => setChatOpen(false)}
              onNotify={notify}
              hintRequest={hintRequest}
              skillRequest={skillRequest}
              onSkillInserted={() => setSkillRequest(null)}
              onOpenProblem={openProblemSlug}
            />
          </>
        )}
      </div>
      <PluginFloatingWindows />
      <footer className="statusbar">
        {problem && <div>
          <span>
            Ln {position.line}, Col {position.column}
          </span>
          <span>UTF-8</span>
        </div>}
      </footer>
      {toast && (
        <div className={`toast ${toastTone}`} role={toastTone === "error" ? "alert" : "status"}>
          {toastTone === "error" ? <CircleAlert size={15} />
            : toastTone === "success" ? <Check size={15} /> : <Info size={15} />}
          {toast}
          <button
            className="icon-button"
            data-tooltip="关闭提示"
            aria-label="关闭提示"
            onClick={() => setToast("")}
          >
            <X size={13} />
          </button>
        </div>
      )}
      {modal === "search" && (
        <Modal title="快速打开题目" onClose={() => setModal(null)} wide>
          <div className="palette-search">
            <Search size={18} />
            <input
              autoFocus
              aria-label="快速搜索题目"
              placeholder="输入题目名称、编号或标签…"
              value={commandQuery}
              onChange={(e) => setCommandQuery(e.target.value)}
            />
          </div>
          <div className="palette-results">
            {searchResults.slice(0, 80).map((p) => (
              <button key={p.id} onClick={() => selectProblem(p.id)}>
                <Hash size={15} />
                <span>
                  <strong>
                    {p.id}. {p.title}
                  </strong>
                  <small>{p.category}</small>
                </span>
                <span
                  className={`difficulty-badge ${difficultyClass(p.difficulty)}`}
                >
                  {p.difficulty}
                </span>
                <CornerIcon />
              </button>
            ))}
            {!searchResults.length && (
              <p className="palette-empty">没有找到匹配的题目。</p>
            )}
            {searchResults.length > 80 && (
              <p className="palette-empty">
                共 {searchResults.length} 题，请输入关键词缩小范围。
              </p>
            )}
          </div>
        </Modal>
      )}
      {modal === "settings" && (
        <Modal title="工作台设置" icon={<Settings2 size={15} />} onClose={() => setModal(null)}>
          <div className="setting-row">
            <div>
              <strong>外观主题</strong>
            </div>
            <Select
              label="外观主题"
              value={theme}
              onChange={(value) => setTheme(value as "light" | "dark")}
              options={[
                { value: "light", label: "浅色 · Light Modern" },
                { value: "dark", label: "深色 · Graphite" },
              ]}
            />
          </div>
          <div className="setting-row">
            <div>
              <strong>编辑器字号</strong>
            </div>
            <Select
              label="编辑器字号"
              value={String(fontSize)}
              onChange={(value) => setFontSize(Number(value))}
              options={[12, 13, 14, 15, 16, 17, 18, 20].map((size) => ({
                value: String(size),
                label: `${size} px`,
              }))}
            />
          </div>
          <ModelSettingsPanel />
          <div className="settings-footnote">
            本机存储 · {catalog.ready ? "力扣题库" : "题库未加载"}{" "}
            {problems.length} 题
          </div>
        </Modal>
      )}
      {modal === "account" && (
        <Modal title="力扣账号" icon={<UserRound size={15} />} onClose={() => setModal(null)}>
          <LeetcodeAccountPanel account={account} />
        </Modal>
      )}
      {modal === "help" && (
        <Modal title="快捷键与说明" onClose={() => setModal(null)}>
          <div className="help-shortcuts">
            {[
              ["搜索题目", "Ctrl K"],
              ["保存代码", "Ctrl S"],
              ["切换题目列表", "Ctrl B"],
              ["切换测试面板", "Ctrl J"],
              ["运行当前测试用例", "Ctrl Enter"],
              ["对话中换行", "Shift Enter"],
            ].map(([name, shortcut]) => (
              <div key={name}>
                <span>{name}</span>
                <kbd>{shortcut}</kbd>
              </div>
            ))}
          </div>
          <p className="help-note">
            题库来源为
            {catalog.ready ? "力扣公开目录，详情按需缓存" : "力扣公开目录，当前尚未加载"}
            。代码、本地笔记和聊天保存在
            {isDesktop ? "桌面应用的本机数据目录" : "当前浏览器"}，登录后的收藏同步力扣默认收藏夹。AI 对话连接
            Java Loop，运行及提交通过力扣完成。
          </p>
          {problem && <a
            className="help-link"
            href={`https://leetcode.cn/problems/${problem.slug}/`}
            target="_blank"
            rel="noreferrer"
          >
            在力扣打开当前题目
            <ExternalLink size={13} />
          </a>}
        </Modal>
      )}
    </div>
  );
}

function CornerIcon() {
  return <Command size={12} className="palette-enter" />;
}
