import { Fragment, useEffect, useRef, useState } from "react";
import {
  ArrowUp,
  BookOpen,
  Check,
  Code2,
  Compass,
  Copy,
  History,
  Lightbulb,
  Plus,
  Sparkles,
  Square,
  X,
} from "lucide-react";
import type { Language, Problem } from "../data/problems";
import { languageFileName } from "../lib/languages";
import { useLoopChat, type LoopChatMessage } from "../lib/useLoopChat";
import { MarkdownMessage } from "./MarkdownMessage";
import { ChatHistory } from "./ChatHistory";
import { ToolActivityCard } from "./chat/ToolActivityCard";
import { TaskChecklist } from "./chat/TaskChecklist";
import { ApprovalCard } from "./chat/ApprovalCard";
import { UserQuestionCard } from "./chat/UserQuestionCard";
import { TokenUsageBar } from "./chat/TokenUsageBar";
import { PluginSlot } from "./plugins/PluginSlot";
import type { SkillDraftRequest } from "../lib/skills/types";
import { useFollowUpSuggestions } from "../lib/learning/useFollowUpSuggestions";
import { readStored, writeStored } from "../lib/storage";
import { useChatScroll } from "../lib/chat/useChatScroll";
import { copyText } from "../lib/clipboard";
import type { ProblemContextPayload } from "../lib/chat/problemContext";

export function ChatPanel({
  owner = "local",
  problem,
  code,
  language,
  onClose,
  onNotify,
  hintRequest,
  skillRequest,
  onSkillInserted,
  onOpenProblem,
}: {
  owner?: string;
  problem: Problem | null;
  code: string;
  language: Language;
  onClose: () => void;
  onNotify: (message: string, tone?: "info" | "success" | "error") => void;
  hintRequest: number;
  skillRequest?: SkillDraftRequest | null;
  onSkillInserted?: () => void;
  onOpenProblem: (slug: string) => void;
}) {
  const chat = useLoopChat(problem?.slug ?? "");
  const { messages, pending } = chat;
  const [suggestionsEnabled, setSuggestionsEnabled] = useState(() => readStored("chat.suggestionsEnabled", true));
  const followUps = useFollowUpSuggestions(owner, chat.sessionId, chat.completedAssistantId, pending, suggestionsEnabled);
  const [input, setInput] = useState("");
  const [includeCode, setIncludeCode] = useState(false);
  const [copiedId, setCopiedId] = useState("");
  const copyResetTimer = useRef<ReturnType<typeof setTimeout> | undefined>(undefined);
  const [historyOpen, setHistoryOpen] = useState(false);
  const historyTrigger = useRef<HTMLButtonElement>(null);
  const chatScroll = useChatScroll(chat.sessionId, chat.loading);
  const textArea = useRef<HTMLTextAreaElement>(null);
  const showStop = pending && !input.trim();
  const composerActionLabel = chat.stopping ? "正在停止…"
    : showStop ? "停止回复" : pending ? "发送补充消息" : "发送消息";

  useEffect(() => () => clearTimeout(copyResetTimer.current), []);

  useEffect(() => {
    if (hintRequest) {
      setInput("给我一点思路提示，先不要直接给答案。");
      textArea.current?.focus();
    }
  }, [hintRequest]);
  useEffect(() => {
    if (!skillRequest) return;
    const prefix = `/${skillRequest.name}`;
    setInput(current => current === prefix || current.startsWith(prefix + " ") ? current : `${prefix} ${current}`);
    const area = textArea.current;
    area?.focus();
    requestAnimationFrame(() => {
      if (area?.isConnected) { area.focus(); area.setSelectionRange(area.value.length, area.value.length); }
    });
    onSkillInserted?.();
  }, [skillRequest, onSkillInserted]);

  async function send() {
    const question = input.trim();
    if (!question || chat.stopping || chat.steering || chat.loading || !chat.sessionId) return;
    const description = problem?.contentHtml
      ? new DOMParser().parseFromString(problem.contentHtml, "text/html").body
          .textContent || ""
      : problem?.description.join("\n") ?? "";
    const problemText = problem ? [
      `当前题目：${problem.id}. ${problem.title} (${problem.slug})`,
      `难度：${problem.difficulty}；标签：${problem.tags.join("、")}`,
      description,
      ...problem.examples.map(
        (example) => `示例输入：${example.input}\n示例输出：${example.output}`,
      ),
      problem.constraints.join("\n"),
    ].join("\n\n") : "";
    const context: ProblemContextPayload = {
      problem: problem ? { slug: problem.slug, text: problemText } : null,
      includeCode: includeCode && Boolean(problem),
      code: includeCode && problem ? { language, text: code } : null,
    };
    if (question.length > 32000 || problemText.length + (context.code?.text.length ?? 0)
        + (context.problem?.slug.length ?? 0) + (context.code?.language.length ?? 0) > 180000) {
      onNotify("消息或附带内容过长，请减少输入或取消附带代码", "error");
      return;
    }
    setInput("");
    if (!await chat.send(question, context)) setInput(current => current || question);
  }

  async function copy(message: LoopChatMessage) {
    try {
      await copyText(message.text);
      clearTimeout(copyResetTimer.current);
      setCopiedId(message.id);
      copyResetTimer.current = setTimeout(() => setCopiedId(""), 1200);
    } catch {
      clearTimeout(copyResetTimer.current);
      setCopiedId("");
      onNotify("复制失败，请手动选择文本复制", "error");
    }
  }

  return (
    <aside className="chat-panel" aria-label="AI 对话">
      <div className="panel-heading chat-heading sidebar-panel-heading">
        <span className="sidebar-panel-title">
          <Sparkles size={15} /><strong>Gode</strong>
        </span>
        <div>
          <button
            ref={historyTrigger}
            className="icon-button"
            data-tooltip="历史会话"
            aria-label="历史会话"
            aria-expanded={historyOpen}
            aria-controls={historyOpen ? "chat-history" : undefined}
            disabled={!chat.supported}
            onClick={() => {
              setHistoryOpen((open) => !open);
            }}
          >
            <History size={16} />
          </button>
          <button
            className="icon-button"
            data-tooltip="新对话（原会话日志保留）"
            aria-label="新对话"
            disabled={pending || chat.loading || !chat.supported}
            onClick={async () => {
              if (await chat.newConversation()) {
                setInput("");
                setCopiedId("");
              }
            }}
          >
            <Plus size={17} />
          </button>
          <button
            className="icon-button"
            data-tooltip="收起对话面板"
            aria-label="收起对话面板"
            onClick={onClose}
          >
            <X size={16} />
          </button>
        </div>
      </div>
      {problem && <div className="chat-context" data-tooltip={problem.title}>
        <span className="chat-problem-icon" aria-hidden="true">
          <BookOpen size={15} strokeWidth={1.8} />
        </span>
        <span className="chat-problem-title">{problem.title}</span>
        <span className="chat-problem-number">#{problem.id}</span>
      </div>}
      <TaskChecklist key={chat.sessionId} todos={chat.todos} />
      <div className="chat-content" ref={chatScroll.viewport} onScroll={chatScroll.onScroll} onWheel={chatScroll.onWheel}>
        <div className="chat-messages" ref={chatScroll.content} aria-live="polite">
          {messages.map((message) =>
            message.role === "tool" ? (
              <Fragment key={message.id}>
                {(message.name !== "ask_user_question" || !chat.questions.some(item => "tool-" + item.request.callId === message.id)) && <ToolActivityCard message={message} />}
                {chat.questions.filter(item => "tool-" + item.request.callId === message.id).map(item =>
                  <UserQuestionCard key={item.request.id} question={item}
                    enabled={pending && !chat.stopping} onAnswer={chat.answerQuestion} />)}
                {chat.approvals.filter(item => "tool-" + item.request.callId === message.id).map(item =>
                  <ApprovalCard key={item.request.id} approval={item}
                    enabled={pending && !chat.stopping} onAnswer={chat.answerApproval} />)}
              </Fragment>
            ) : (
              <article
                key={message.id}
                className={`chat-message ${message.role}`}
              >
                {message.role === "assistant" && (
                  <div className="message-author">
                    <span className="mini-logo">
                      <Code2 size={12} />
                    </span>
                    Gode
                  </div>
                )}
                {message.role === "assistant" ? (
                  <MarkdownMessage text={message.text} onOpenProblem={onOpenProblem} />
                ) : (
                  <div className="message-body">{message.text}{message.delivery && <small className="message-delivery" role="status">
                    {message.delivery === "sending" ? "正在发送…" : message.delivery === "queued" ? "等待下一步读取" : message.delivery === "cancelled" ? "未执行 · 已取消" : "发送未确认，请核对记录"}
                  </small>}</div>
                )}
                <button
                  className="icon-button copy-message"
                  data-tooltip={copiedId === message.id ? "已复制" : message.role === "user" ? "复制消息" : "复制回复"}
                  aria-label={message.role === "user" ? "复制消息" : "复制回复"}
                  onClick={() => void copy(message)}
                >
                  {copiedId === message.id ? (
                    <Check size={12} />
                  ) : (
                    <Copy size={12} />
                  )}
                </button>
              </article>
            ),
          )}
          {pending && (
            <div className="typing-indicator">
              <span />
              <span />
              <span />
              <small>{chat.stopping ? "正在停止…" : chat.questions.some(item => item.answer === null) ? "等待你的回答…" : "正在处理…"}</small>
            </div>
          )}
          {chat.loading && (
            <p className="chat-notice" role="status">
              正在连接 Java Loop…
            </p>
          )}
          {chat.notice && (
            <p className="chat-notice" role="status">
              {chat.notice}
            </p>
          )}
          {chat.error && (
            <div className="chat-error" role="alert">
              {chat.error}
              {!pending && !chat.loading && (
                <button onClick={() => void chat.retry()}>重新连接</button>
              )}
            </div>
          )}
        </div>
      </div>
      <div className="chat-composer-wrap">
        <TokenUsageBar usage={chat.usage} pending={pending} />
        {suggestionsEnabled && !pending && (followUps.questions.length > 0 || followUps.loading || followUps.error) && <div className="follow-up-suggestions" aria-label="下一步提问">
          {followUps.loading && <small>正在整理下一步提问…</small>}
          {followUps.questions.map(question => <button key={question} title={question} onClick={() => { setInput(question); textArea.current?.focus(); }}>{question}</button>)}
          {followUps.error && <small>提问建议暂不可用 <button onClick={followUps.retry}>重试</button></small>}
        </div>}
        <PluginSlot slot="chat.composer" />
        {problem && <div className="chat-starters">
          {[
            {
              icon: Lightbulb,
              title: "提示",
              text: "给我一点思路提示，先不要直接给答案。",
            },
            {
              icon: Code2,
              title: "检查代码",
              text: "帮我检查当前代码，看看有什么问题。",
            },
            {
              icon: Compass,
              title: "其他解法",
              text: "这道题还有哪些解题思路？",
            },
            {
              icon: BookOpen,
              title: "相似题",
              text: "结合当前题目的难度、相似性和我的通过状态，推荐 1–3 道适合接着练的题，说明理由并给出可点击的题目链接。",
            },
          ].map((item) => (
            <button
              key={item.title}
              className="starter-card"
              onClick={() => {
                setInput(item.text);
                textArea.current?.focus();
              }}
            >
              <item.icon size={14} />
              <span>{item.title}</span>
            </button>
          ))}
        </div>}
        <div className="chat-composer">
          <div className="attached-context">
            {includeCode && problem && (
              <span>
                <Code2 size={12} />
                {languageFileName(language)}
              </span>
            )}
          </div>
          <textarea
            ref={textArea}
            aria-label="向 Gode 提问"
            placeholder={pending ? "补充要求，将在下一步读取…" : "输入问题…"}
            rows={3}
            value={input}
            onChange={(event) => setInput(event.target.value)}
            onKeyDown={(event) => {
              if (
                event.key === "Enter" &&
                !event.shiftKey &&
                !event.ctrlKey &&
                !event.metaKey &&
                !event.nativeEvent.isComposing
              ) {
                event.preventDefault();
                void send();
              }
            }}
          />
          <div className="composer-toolbar">
            <label>
              <input
                type="checkbox"
                checked={includeCode && Boolean(problem)}
                disabled={!problem}
                onChange={(e) => setIncludeCode(e.target.checked)}
              />
              <Code2 size={13} />
              附带代码
            </label>
            <label>
              <input
                type="checkbox"
                checked={suggestionsEnabled}
                onChange={(e) => {
                  const enabled = e.target.checked;
                  setSuggestionsEnabled(enabled);
                  if (!writeStored("chat.suggestionsEnabled", enabled)) onNotify("提问建议设置保存失败，重启后可能恢复默认值");
                }}
              />
              <Sparkles size={13} />
              提问建议
            </label>
            <button
              type="button"
              className="send-button"
              data-tooltip={composerActionLabel}
              aria-label={composerActionLabel}
              disabled={
                chat.stopping || (!showStop && (chat.steering || !input.trim() || chat.loading || !chat.sessionId))
              }
              onClick={() => { if (showStop) void chat.stop(); else void send(); }}
            >
              {showStop ? <Square size={12} fill="currentColor" /> : <ArrowUp size={17} />}
            </button>
          </div>
        </div>
      </div>
      {historyOpen && (
        <ChatHistory
          triggerRef={historyTrigger}
          currentSessionId={chat.sessionId}
          busy={pending || chat.loading}
          onDelete={async (id) => {
            const current = id === chat.sessionId;
            const deleted = await chat.deleteConversation(id);
            if (deleted && current) {
              setInput("");
              setCopiedId("");
            }
            return deleted;
          }}
          onSelect={async (id) => {
            const opened = await chat.selectConversation(id);
            if (opened) {
              setInput("");
              setCopiedId("");
            }
            return opened;
          }}
          onClose={() => setHistoryOpen(false)}
        />
      )}
    </aside>
  );
}
