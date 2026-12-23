import { useEffect, useRef, useState } from "react";
import type { EditorEditResult, EditorProposal, EditorReply, EditorRequest, EditorSnapshot } from "./types";

/** 页面只提交一次确认结果；已结算记录用于确认“应用与取消同时发生”时的真实结果。 */
export function useEditorTools(options: {
  snapshot: () => EditorSnapshot;
  apply: (base: EditorSnapshot, content: string) => EditorSnapshot;
  showEditor: () => void;
  notify: (message: string) => void;
}) {
  const latest = useRef(options); latest.current = options;
  const current = useRef<EditorProposal | null>(null);
  const settled = useRef(new Map<string, EditorReply>());
  const [proposal, setProposal] = useState<EditorProposal | null>(null);
  const [showDiff, setShowDiff] = useState(true);

  function reply(request: EditorRequest, result?: EditorSnapshot | EditorEditResult, failure?: unknown) {
    const error = failure as { code?: string; message?: string } | undefined;
    const frame: EditorReply = { taskId: request.taskId, requestId: request.requestId, sessionId: request.sessionId,
      ok: !error, ...(error ? { code: error.code || "EDITOR_OPERATION_FAILED", error: error.message || "编辑器操作失败" } : { result }) };
    settled.current.set(request.taskId, frame);
    while (settled.current.size > 64) settled.current.delete(settled.current.keys().next().value!);
    void window.godeDesktop?.editorReply(frame).catch(() => latest.current.notify("修改结果未能确认，请停止后重新读取代码核对。"));
  }
  function finish(status: EditorEditResult["status"], message: string, version?: string) {
    const active = current.current;
    if (!active) return;
    current.current = null; setProposal(null);
    reply(active.request, { status, documentId: active.base.documentId, message, ...(version ? { baseVersion: version } : {}) });
  }
  useEffect(() => {
    const unsubscribe = window.godeDesktop?.onEditorRequest(request => {
      const previous = settled.current.get(request.taskId);
      if (previous) { void window.godeDesktop?.editorReply(previous).catch(() => {}); return; }
      if (request.type === "cancel") {
        if (current.current?.request.taskId === request.taskId) finish("cancelled", "已取消修改建议，未应用代码。");
        return;
      }
      try {
        const snapshot = latest.current.snapshot();
        if (snapshot.content.length > 200000) throw new Error("当前代码超过 200000 字符，无法通过此工具读取。");
        if (request.operation === "read_editor") { reply(request, snapshot); return; }
        const { base, arguments: args } = request;
        if (request.operation !== "propose_editor_edit" || !base || !args) throw new Error("修改建议参数无效。");
        if (current.current) throw new Error("已有待处理的修改建议，请先接受或拒绝。");
        if (!snapshot.editable || snapshot.documentId !== base.documentId || snapshot.baseVersion !== base.baseVersion
            || snapshot.content !== base.content || args.documentId !== base.documentId || args.baseVersion !== base.baseVersion) {
          reply(request, { status: "conflict", documentId: base.documentId, message: "题目、语言或代码已变化，请重新 read_editor 后提出建议。" }); return;
        }
        if (args.content === base.content) { reply(request, { status: "unchanged", documentId: base.documentId, message: "建议与当前代码相同，未发生修改。" }); return; }
        const next = { request, base, content: args.content, summary: args.summary };
        current.current = next; setProposal(next); setShowDiff(true); latest.current.showEditor();
      } catch (failure) { reply(request, undefined, failure); }
    });
    return () => {
      unsubscribe?.();
      const active = current.current;
      if (active) {
        current.current = null;
        reply(active.request, { status: "cancelled", documentId: active.base.documentId, message: "编辑区已关闭，未应用修改建议。" });
      }
    };
  }, []);

  function accept() {
    const active = current.current;
    if (!active) return;
    try {
      const applied = latest.current.apply(active.base, active.content);
      finish("applied", "用户已接受 Diff，代码已更新并本地保存；未运行、未提交力扣。", applied.baseVersion);
      latest.current.notify("已应用修改，可撤销恢复原代码");
    } catch (failure) {
      const error = failure as { code?: string; message?: string };
      if (error.code === "EDITOR_VERSION_CONFLICT") {
        finish("conflict", "代码或题目已变化，未应用旧建议。请重新读取。");
      } else {
        current.current = null; setProposal(null); reply(active.request, undefined, error);
      }
      latest.current.notify(error.message || "修改未完成，请核对当前代码");
    }
  }
  return { proposal, showDiff, setShowDiff, accept, reject: () => finish("rejected", "用户拒绝了此次修改，代码未改变。") };
}
