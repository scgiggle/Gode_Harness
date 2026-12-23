import type { Language } from "../../data/problems";

export interface EditorSnapshot {
  status: "read";
  documentId: string;
  baseVersion: string;
  problemSlug: string;
  title: string;
  language: Language;
  content: string;
  editable: boolean;
}
export interface EditorRequest {
  type: "request" | "cancel";
  taskId: string;
  requestId: string;
  sessionId: string;
  operation?: "read_editor" | "propose_editor_edit";
  arguments?: { documentId: string; baseVersion: string; content: string; summary: string };
  base?: EditorSnapshot;
}
export interface EditorEditResult {
  status: "applied" | "rejected" | "cancelled" | "conflict" | "unchanged";
  documentId: string;
  baseVersion?: string;
  message: string;
}
export interface EditorReply {
  taskId: string;
  requestId: string;
  sessionId: string;
  ok: boolean;
  result?: EditorSnapshot | EditorEditResult;
  code?: string;
  error?: string;
}
export interface EditorProposal {
  request: EditorRequest;
  base: EditorSnapshot;
  content: string;
  summary: string;
}
