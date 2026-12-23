import { useCallback, useEffect, useRef, useState } from "react";
import { readStored, writeStored } from "./storage";
import type { TodoItem, ApprovalView, UserQuestionView, UserQuestionAnswer } from "./chat/interaction";
import type { ToolActivity } from "./chat/toolActivity";
import type { SessionTokenUsage } from "./chat/tokenUsage";
import type { ProblemContextPayload } from "./chat/problemContext";

export interface LoopChatMessage extends ToolActivity {
  id: string;
  role: "user" | "assistant" | "tool";
  text: string;
  context?: boolean;
  delivery?: "sending" | "queued" | "cancelled" | "unconfirmed";
}
export interface LoopChatSession {
  sessionId: string;
  model: string;
  messages: LoopChatMessage[];
  todos: TodoItem[];
  approvals: ApprovalView[];
  questions: UserQuestionView[];
  usage?: SessionTokenUsage;
}
export interface LoopChatSummary {
  sessionId: string;
  title: string;
  preview: string;
  updatedAt: string;
  messageCount: number;
  available: boolean;
}
export interface LoopChatHistoryPage {
  sessions: LoopChatSummary[];
  hasMore: boolean;
  nextOffset: number;
}

const ACTIVE_SESSION_KEY = "loop-session.active";
export type LoopChatEvent = { requestId: string } & (
  | { type: "started" }
  | { type: "usage"; usage: SessionTokenUsage }
  | { type: "todos"; todos: TodoItem[] }
  | { type: "approval"; approval: ApprovalView }
  | { type: "question"; question: UserQuestionView }
  | { type: "user"; message: LoopChatMessage }
  | { type: "delta"; step: number; text: string }
  | { type: "assistant"; step: number; message: LoopChatMessage }
  | {
      type: "tool";
      id: string;
      name: string;
    } & ToolActivity
  | { type: "done"; reason: string; message: string }
  | { type: "error"; message: string }
);

function errorMessage(error: unknown) {
  return error instanceof Error
    ? error.message.replace(
        /^Error invoking remote method '[^']+': (Error: )?/,
        "",
      )
    : "聊天连接失败，请重试";
}

// 连接结束不能证明远端操作未生效；无最终结果的卡片明确标为待核实。
function settleRunningTools(messages: LoopChatMessage[]): LoopChatMessage[] {
  return messages.map((message) => message.role === "tool" && message.status === "running"
    ? { ...message, status: "interrupted" } : message);
}

/** 会话独立于题目；只保存当前会话 ID，历史始终从 Java 日志恢复。 */
export function useLoopChat(problemKey: string) {
  // 首次迁移沿用打开页面时那道题的旧会话，其余旧会话仍可从历史列表打开。
  const [legacySessionId] = useState(() =>
    readStored<string>(`loop-session.${problemKey}`, ""),
  );
  const [todos, setTodos] = useState<TodoItem[]>([]);
  const [approvals, setApprovals] = useState<ApprovalView[]>([]);
  const [questions, setQuestions] = useState<UserQuestionView[]>([]);
  const [steering, setSteering] = useState(false);
  const steeringRequest = useRef(false);
  const [messages, setMessages] = useState<LoopChatMessage[]>([]);
  const [usage, setUsage] = useState<SessionTokenUsage | null>(null);
  const [sessionId, setSessionId] = useState("");
  const [model, setModel] = useState("");
  const [loading, setLoading] = useState(true);
  const [pending, setPending] = useState(false);
  const [stopping, setStopping] = useState(false);
  const [error, setError] = useState("");
  const [notice, setNotice] = useState("");
  const [completedAssistantId, setCompletedAssistantId] = useState("");
  const mounted = useRef(false);
  const active = useRef("");
  const session = useRef("");
  const opening = useRef(0);
  const deleting = useRef(false);
  const pendingOpen = useRef<{
    id: string;
    promise: Promise<LoopChatSession>;
  } | null>(null);
  const supported = Boolean(window.godeDesktop?.chat);

  const open = useCallback(
    async (target?: string | null) => {
      if (
        active.current ||
        deleting.current ||
        (target !== undefined && pendingOpen.current)
      )
        return false;
      const bridge = window.godeDesktop?.chat;
      if (!bridge) {
        setLoading(false);
        setError("请在桌面应用中使用 Java Loop 对话");
        return false;
      }
      const epoch = ++opening.current;
      setLoading(true);
      setError("");
      setNotice("");
      setCompletedAssistantId("");
      let request: { id: string; promise: Promise<LoopChatSession> } | null =
        null;
      try {
        const id =
          target === null
            ? ""
            : (target ??
              readStored<string>(ACTIVE_SESSION_KEY, legacySessionId));
        // StrictMode 的启动 effect 会重放，共享同一次请求，避免产生两个空会话。
        request = pendingOpen.current;
        if (!request || request.id !== id) {
          request = {
            id,
            promise: bridge("open", id ? { sessionId: id } : {}),
          };
          pendingOpen.current = request;
        }
        const result = await request.promise;
        if (!mounted.current || epoch !== opening.current) return false;
        session.current = result.sessionId;
        setSessionId(result.sessionId);
        setModel(result.model);
        setUsage(result.usage ?? null);
        setMessages(result.messages);
        setTodos(result.todos ?? []);
        setApprovals(result.approvals ?? []);
        setQuestions(result.questions ?? []);
        if (!writeStored(ACTIVE_SESSION_KEY, result.sessionId))
          setError(
            "会话标识保存失败，重启前请保留会话 ID：" + result.sessionId,
          );
        return true;
      } catch (failure) {
        if (mounted.current && epoch === opening.current)
          setError(errorMessage(failure));
        return false;
      } finally {
        if (pendingOpen.current === request) pendingOpen.current = null;
        if (mounted.current && epoch === opening.current) setLoading(false);
      }
    },
    [legacySessionId],
  );

  useEffect(() => {
    mounted.current = true;
    const unsubscribe = window.godeDesktop?.onChatEvent((frame) => {
      if (!mounted.current || frame.requestId !== active.current) return;
      const provisionalId =
        "stream-" + frame.requestId + ("step" in frame ? "-" + frame.step : "");
      if (frame.type === "usage") {
        setUsage(frame.usage);
      } else if (frame.type === "todos") {
        setTodos(frame.todos);
      } else if (frame.type === "approval") {
        setApprovals(old => old.some(item => item.request.id === frame.approval.request.id)
          ? old.map(item => item.request.id === frame.approval.request.id ? frame.approval : item)
          : [...old, frame.approval]);
      } else if (frame.type === "user") {
        setMessages(old => old.some(message => message.id === frame.message.id || message.id === frame.requestId)
          ? old.map(message => message.id === frame.message.id || message.id === frame.requestId ? frame.message : message)
          : [...old, frame.message]);
      } else if (frame.type === "question") {
        setQuestions(old => old.some(item => item.request.id === frame.question.request.id)
          ? old.map(item => item.request.id === frame.question.request.id ? frame.question : item)
          : [...old, frame.question]);
      } else if (frame.type === "delta") {
        setMessages((old) => {
          const found = old.some((message) => message.id === provisionalId);
          return found
            ? old.map((message) =>
                message.id === provisionalId
                  ? { ...message, text: message.text + frame.text }
                  : message,
              )
            : [
                ...old,
                { id: provisionalId, role: "assistant", text: frame.text },
              ];
        });
      } else if (frame.type === "assistant") {
        // The committed message replaces the transient prefix, including cancellation corrections.
        setMessages((old) => {
          const found = old.some((message) => message.id === provisionalId);
          if (!frame.message.text)
            return old.filter((message) => message.id !== provisionalId);
          return found
            ? old.map((message) =>
                message.id === provisionalId ? frame.message : message,
              )
            : [...old, frame.message];
        });
      } else if (frame.type === "tool") {
        const tool: LoopChatMessage = {
          id: frame.id,
          role: "tool",
          text: frame.name,
          status: frame.status,
          name: frame.name,
          arguments: frame.arguments,
          result: frame.result,
          errorCode: frame.errorCode,
          startedAt: frame.startedAt,
          durationMs: frame.durationMs,
          action: frame.action,
          target: frame.target,
        };
        setMessages((old) =>
          old.some((message) => message.id === tool.id)
            ? old.map((message) => (message.id === tool.id ? tool : message))
            : [...old, tool],
        );
      } else if (frame.type === "error") {
        setError(frame.message);
        setMessages((old) =>
          settleRunningTools(old.filter((message) => message.id !== frame.requestId)),
        );
      } else if (frame.type === "done") {
        setMessages((old) =>
          settleRunningTools(old.filter((message) => message.id !== frame.requestId)),
        );
        if (frame.reason === "error") setError(frame.message);
        else setNotice(frame.message);
      }
    });
    void open();
    return () => {
      mounted.current = false;
      opening.current++;
      unsubscribe?.();
      const requestId = active.current;
      if (requestId)
        void window.godeDesktop?.chat("cancel", { requestId }).catch(() => {});
    };
  }, [open]);

  async function send(text: string, context: ProblemContextPayload) {
    if (active.current) return steer(text, context);
    const bridge = window.godeDesktop?.chat;
    if (
      !bridge ||
      !session.current ||
      active.current ||
      deleting.current ||
      loading ||
      !text.trim()
    )
      return false;
    const requestId = crypto.randomUUID();
    active.current = requestId;
    setCompletedAssistantId("");
    setPending(true);
    setStopping(false);
    setError("");
    setNotice("");
    setMessages((old) => [
      ...old,
      { id: requestId, role: "user", text, context: Boolean(context.problem) },
    ]);
    try {
      const result = await bridge("send", {
        sessionId: session.current,
        requestId,
        text,
        problemContext: context,
      });
      // 新界面插件同时加载时，IPC 事件可能晚于 invoke 返回。用已提交日志收敛最终视图。
      const saved = await bridge("open", { sessionId: session.current });
      if (mounted.current) {
        setMessages(saved.messages);
        setUsage(saved.usage ?? null);
        setTodos(saved.todos ?? []);
        setApprovals(saved.approvals ?? []);
        setQuestions(saved.questions ?? []);
        if (result.completion?.type === "done" && result.completion.reason === "completed")
          setCompletedAssistantId([...saved.messages].reverse().find(message => message.role === "assistant")?.id ?? "");
        if (
          result.completion?.type === "error" ||
          result.completion?.reason === "error"
        )
          setError(result.completion.message);
        else if (result.completion) setNotice(result.completion.message);
      }
    } catch (failure) {
      if (mounted.current) {
        setError(errorMessage(failure));
        // Reconcile against durable history if transport failed after partial output.
        try {
          const saved = await bridge("open", { sessionId: session.current });
          if (mounted.current) {
            setMessages(saved.messages); setTodos(saved.todos ?? []); setApprovals(saved.approvals ?? []); setQuestions(saved.questions ?? []);
            setUsage(saved.usage ?? null);
          }
        } catch {
          /* Keep the visible prefix with an explicit connection error until recovery is possible. */
        }
      }
    } finally {
      if (active.current === requestId) active.current = "";
      if (mounted.current) {
        setMessages(settleRunningTools);
        setPending(false);
        setStopping(false);
      }
    }
    return true;
  }

  async function answerApproval(id: string, allow: boolean) {
    const requestId = active.current;
    if (!requestId || stopping || !window.godeDesktop) return false;
    try {
      await window.godeDesktop.chat("approval", { requestId, sessionId: session.current, approvalId: id, allow });
      return true;
    } catch (failure) {
      if (mounted.current && active.current === requestId) setError(errorMessage(failure));
      return false;
    }
  }

  async function steer(text: string, context: ProblemContextPayload) {
    const bridge = window.godeDesktop?.chat, requestId = active.current;
    if (!bridge || !requestId || stopping || steeringRequest.current || !text.trim()) return false;
    const messageId = crypto.randomUUID();
    steeringRequest.current = true; setSteering(true); setError("");
    setMessages(old => [...old, { id: messageId, role: "user", text, context: Boolean(context.problem), delivery: "sending" }]);
    try {
      await bridge("steer", { requestId, sessionId: session.current, messageId, text, problemContext: context });
      if (mounted.current) setMessages(old => old.map(message => message.id === messageId && message.delivery === "sending"
        ? { ...message, delivery: "queued" } : message));
      return true;
    } catch (failure) {
      if (mounted.current) {
        setError(errorMessage(failure));
        setMessages(old => old.map(message => message.id === messageId && message.delivery === "sending"
          ? { ...message, delivery: "unconfirmed" } : message));
      }
      return false;
    } finally { steeringRequest.current = false; if (mounted.current) setSteering(false); }
  }

  async function answerQuestion(id: string, answer: UserQuestionAnswer) {
    const requestId = active.current;
    if (!requestId || stopping || !window.godeDesktop) return false;
    try {
      await window.godeDesktop.chat("question", { requestId, sessionId: session.current, questionId: id, answer });
      return true;
    } catch (failure) {
      if (mounted.current && active.current === requestId) setError(errorMessage(failure));
      return false;
    }
  }

  async function stop() {
    if (!active.current || stopping) return;
    setStopping(true);
    try {
      await window.godeDesktop?.chat("cancel", { requestId: active.current });
    } catch (failure) {
      if (mounted.current) {
        setError(errorMessage(failure));
        setStopping(false);
      }
    }
  }

  async function deleteConversation(id: string) {
    const bridge = window.godeDesktop?.chat;
    if (!bridge || active.current || pendingOpen.current || deleting.current)
      return false;
    deleting.current = true;
    setLoading(true);
    setError("");
    try {
      const result = await bridge("delete", { sessionId: id });
      if (!result.ok) throw new Error("会话删除失败，请重试");
      if (session.current === id) {
        // 先清除已删除的 ID，创建替代会话失败时，重试也不会恢复旧对话。
        session.current = "";
        setSessionId("");
        setMessages([]); setTodos([]); setApprovals([]); setQuestions([]);
        setUsage(null);
        setNotice("");
        writeStored(ACTIVE_SESSION_KEY, "");
        deleting.current = false;
        await open(null);
      }
      return true;
    } catch (failure) {
      if (mounted.current) setError(errorMessage(failure));
      return false;
    } finally {
      deleting.current = false;
      if (mounted.current) setLoading(false);
    }
  }

  return {
    messages,
    usage,
    todos,
    approvals,
    questions,
    answerQuestion,
    steering,
    answerApproval,
    sessionId,
    model,
    loading,
    pending,
    stopping,
    error,
    notice,
    completedAssistantId,
    supported,
    send,
    stop,
    retry: () => open(),
    newConversation: () => open(null),
    selectConversation: (id: string) => open(id),
    deleteConversation,
  };
}
