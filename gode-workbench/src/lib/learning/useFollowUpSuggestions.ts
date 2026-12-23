import { useEffect, useRef, useState } from "react";
import { learningError } from "./useMistakeBook";

export function useFollowUpSuggestions(owner: string, sessionId: string, assistantId: string, pending: boolean, enabled = true) {
  const [questions, setQuestions] = useState<string[]>([]), [loading, setLoading] = useState(false), [error, setError] = useState("");
  const [retry, setRetry] = useState(0);
  const epoch = useRef(0);
  useEffect(() => {
    const version = ++epoch.current; setQuestions([]); setError(""); setLoading(false);
    if (!enabled || !assistantId || !sessionId || pending || !window.godeDesktop?.learningCoach) return;
    setLoading(true);
    // 下一次事件循环立即发起，同时让 StrictMode 重放有机会撤销重复请求。
    const timer = setTimeout(() => {
      void window.godeDesktop!.learningCoach("suggestions", { owner, sessionId, assistantId }).then(result => {
        if (version === epoch.current && result.assistantId === assistantId) setQuestions(result.questions.slice(0, 2));
      }).catch(cause => { if (version === epoch.current) setError(learningError(cause)); })
        .finally(() => { if (version === epoch.current) setLoading(false); });
    }, 0);
    return () => { clearTimeout(timer); epoch.current++; };
  }, [owner, sessionId, assistantId, pending, retry, enabled]);
  return { questions, loading, error, retry: () => setRetry(n => n + 1) };
}
