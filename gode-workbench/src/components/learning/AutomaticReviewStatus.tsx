import { LoaderCircle, BookOpenCheck, RotateCcw } from "lucide-react";
import type { AutomaticReview } from "../../lib/learning/useAutomaticReview";
import type { MistakeDraft } from "../../lib/learning/types";

export function AutomaticReviewStatus({ review, onOpen, onRetry }: {
  review?: AutomaticReview; onOpen: (draft: MistakeDraft) => void; onRetry: () => void;
}) {
  if (!review) return null;
  return <div className="automatic-review-status" role="status">
    {review.state === "loading" ? <><LoaderCircle size={13} className="notes-spin" /><span>正在生成复盘草稿…</span></>
      : review.state === "ready" ? <><BookOpenCheck size={14} /><span>复盘草稿已生成</span><button onClick={() => review.draft && onOpen(review.draft)}>查看并收录</button></>
      : <><span>{review.error || "复盘暂未生成"}</span><button onClick={onRetry}><RotateCcw size={12} />重试复盘</button></>}
  </div>;
}
