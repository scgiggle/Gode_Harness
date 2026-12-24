/// <reference types="vite/client" />

interface Window {
  godeDesktop?: {
    readonly isDesktop: true;
    readonly platform: string;
    writeClipboard(text: string): Promise<void>;
    learningCoach(action: "review", params: { owner: string; draft: import("./lib/learning/types").MistakeDraft; statusCode: number; description: string }): Promise<import("./lib/learning/types").MistakeDraft>;
    learningCoach(action: "recommend", params: { owner: string; problemSlug: string }): Promise<import("./lib/learning/types").PracticeRecommendations>;
    learningCoach(action: "memories", params: { owner: string }): Promise<{ memories: import("./lib/learning/types").LearningMemory[] }>;
    learningCoach(action: "forget" | "clear-memory", params: { owner: string; id?: string }): Promise<{ ok: boolean }>;
    learningCoach(action: "suggestions", params: { owner: string; sessionId: string; assistantId: string }): Promise<{ questions: string[]; assistantId: string }>;
    modelSettings(action: "get"): Promise<import("./lib/modelSettings").ModelSettingsView>;
    modelSettings(action: "save", params: import("./lib/modelSettings").ModelSettingsDraft): Promise<import("./lib/modelSettings").ModelSettingsView>;
    modelSettings(action: "models", params: import("./lib/modelSettings").ModelSettingsDraft): Promise<{ models: string[] }>;
    modelSettings(action: "test", params: import("./lib/modelSettings").ModelSettingsDraft): Promise<{ ok: boolean; model: string; latencyMs: number }>;
    editorReply(reply: import("./lib/editor/types").EditorReply): Promise<{ ok: boolean }>;
    onEditorRequest(listener: (request: import("./lib/editor/types").EditorRequest) => void): () => void;
    skills(action: "list"): Promise<import("./lib/skills/types").SkillCatalog>;
    skills(action: "get", params: { name: string }): Promise<import("./lib/skills/types").SkillDefinition>;
    skills(action: "enable" | "disable" | "remove", params: { name: string }): Promise<{ ok: boolean }>;
    mistakeBook(action: "list", params: import("./lib/learning/types").MistakeParams): Promise<import("./lib/learning/types").MistakePage>;
    mistakeBook(action: "get", params: import("./lib/learning/types").MistakeParams): Promise<import("./lib/learning/types").MistakeDetail>;
    mistakeBook(action: "save" | "status" | "delete", params: import("./lib/learning/types").MistakeParams): Promise<unknown>;
    onLearningChanged(listener: (event: import("./lib/learning/types").LearningChanged) => void): () => void;
    plugins(
      action: "list",
    ): Promise<{ plugins: import("./lib/plugins/types").WorkbenchPlugin[] }>;
    plugins(
      action: "enable" | "disable" | "remove" | "report",
      params: import("./lib/plugins/types").PluginParams,
    ): Promise<unknown>;
    chat(
      action: "history",
      params?: { offset?: number },
    ): Promise<import("./lib/useLoopChat").LoopChatHistoryPage>;
    chat(
      action: "open",
      params?: { sessionId?: string },
    ): Promise<import("./lib/useLoopChat").LoopChatSession>;
    chat(
      action: "delete",
      params: { sessionId: string },
    ): Promise<{ ok: boolean }>;
    chat(
      action: "send",
      params: {
        sessionId: string;
        requestId: string;
        text: string;
        context?: string;
        problemContext?: import("./lib/chat/problemContext").ProblemContextPayload;
      },
    ): Promise<{
      ok: boolean;
      completion?: { type: "done" | "error"; reason?: string; message: string };
    }>;
    chat(
      action: "cancel",
      params: { requestId: string },
    ): Promise<{ ok: boolean }>;
    chat(
      action: "approval",
      params: { requestId: string; sessionId: string; approvalId: string; allow: boolean },
    ): Promise<{ ok: boolean }>;
    chat(
      action: "steer",
      params: { requestId: string; sessionId: string; messageId: string; text: string; context?: string;
        problemContext?: import("./lib/chat/problemContext").ProblemContextPayload },
    ): Promise<{ ok: boolean }>;
    chat(
      action: "question",
      params: { requestId: string; sessionId: string; questionId: string; answer: import("./lib/chat/interaction").UserQuestionAnswer },
    ): Promise<{ ok: boolean }>;
    onChatEvent(
      listener: (event: import("./lib/useLoopChat").LoopChatEvent) => void,
    ): () => void;
    leetcodeAccount(
      action: "status" | "login" | "confirm-login" | "sync" | "sync-full" | "logout",
    ): Promise<import("./lib/useLeetcodeAccount").LeetcodeAccountState>;
    leetcodeNotes(
      action: "list", params: { accountSlug: string; problemSlug: string; offset?: number },
    ): Promise<import("./lib/useLeetcodeNotes").LeetcodeNotePage>;
    leetcodeFavorites(
      action: "list", params: { accountSlug: string },
    ): Promise<import("./lib/useLeetcodeFavorites").LeetcodeFavoritesSnapshot>;
    leetcodeFavorites(
      action: "set", params: { accountSlug: string; problemSlug: string; favorited: boolean },
    ): Promise<import("./lib/useLeetcodeFavorites").LeetcodeFavoritesSnapshot>;
    leetcodeNotes(
      action: "save", params: import("./lib/useLeetcodeNotes").NoteSaveParams,
    ): Promise<import("./lib/useLeetcodeNotes").LeetcodeNoteSave>;
    leetcodeNotes(
      action: "reconcile", params: import("./lib/useLeetcodeNotes").NoteSaveParams,
    ): Promise<import("./lib/useLeetcodeNotes").LeetcodeNoteReconcile>;
    leetcodeNotes(
      action: "delete", params: import("./lib/useLeetcodeNotes").NoteDeleteParams,
    ): Promise<import("./lib/useLeetcodeNotes").LeetcodeNoteDelete>;
    leetcodeNotes(
      action: "acknowledge", params: { accountSlug: string; problemSlug: string; noteId?: string },
    ): Promise<{ status: "acknowledged" }>;
    leetcodeSolutions(
      action: "list", params: { problemSlug: string; offset?: number },
    ): Promise<import("./lib/useProblemSolutions").SolutionPage>;
    leetcodeSolutions(
      action: "detail", params: { problemSlug: string; slug: string },
    ): Promise<import("./lib/useProblemSolutions").SolutionDetail>;
    leetcodeSolutions(
      action: "video", params: { problemSlug: string; slug: string; uuid: string },
    ): Promise<import("./lib/useProblemSolutions").SolutionVideoInfo>;
    leetcodeSolutions(
      action: "comments", params: { problemSlug: string; slug: string; offset?: number; order?: import("./lib/useSolutionComments").CommentOrder },
    ): Promise<import("./lib/useSolutionComments").SolutionCommentPage>;
    leetcodeSolutions(
      action: "comment-replies", params: { problemSlug: string; slug: string; commentId: string; offset?: number; order?: import("./lib/useSolutionComments").CommentOrder },
    ): Promise<import("./lib/useSolutionComments").SolutionCommentPage>;
    leetcodeSubmission(
      action: "submit" | "run",
      params: {
        slug: string;
        language: import("./data/problems").Language;
        code: string;
        input?: string;
        caseIndex?: number;
      },
    ): Promise<import("./lib/useLeetcodeSubmission").SubmissionTicket>;
    leetcodeSubmission(
      action: "check",
      params: {
        submissionId: string;
        kind?: import("./lib/useLeetcodeSubmission").ExecutionKind;
      },
    ): Promise<import("./lib/useLeetcodeSubmission").SubmissionCheck>;
    leetcodeSubmission(
      action: "history",
      params: { accountSlug: string; slug: string; offset?: number; lastKey?: string },
    ): Promise<import("./lib/useSubmissionHistory").SubmissionHistoryPage>;
    leetcodeSubmission(
      action: "history-detail",
      params: { accountSlug: string; submissionId: string },
    ): Promise<import("./lib/useSubmissionHistory").HistoricalSubmissionDetail>;
    leetcodeSubmission(
      action: "history-statistics",
      params: { accountSlug: string; submissionId: string },
    ): Promise<import("./lib/useSubmissionHistory").HistoricalSubmissionStatistics>;
    leetcodeSubmission(
      action: "statistics",
      params: { submissionId: string },
    ): Promise<import("./lib/useLeetcodeSubmission").SubmissionStatistics>;
    onLeetcodeAccount(
      listener: (
        state: import("./lib/useLeetcodeAccount").LeetcodeAccountState,
      ) => void,
    ): () => void;
    setTheme(theme: "dark" | "light"): void;
    catalog(
      action: "status" | "sync" | "problems" | "detail",
      params?: { skip?: number; slug?: string },
    ): Promise<unknown>;
  };
}
