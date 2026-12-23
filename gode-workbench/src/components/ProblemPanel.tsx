import { useState } from "react";
import { ArrowLeft, ArrowRight, BookOpen, Braces, FileText } from "lucide-react";
import type { Problem } from "../data/problems";
import type { LeetcodeProgress } from "../lib/useLeetcodeAccount";
import { ProblemDescription } from "./ProblemDescription";
import { ProblemSolutions } from "./ProblemSolutions";
import { ProblemNotes } from "./ProblemNotes";
import type { ProblemSolution } from "../lib/useProblemSolutions";

export function ProblemPanel({
  problem,
  index,
  total,
  bookmarked,
  bookmarkBusy,
  bookmarkError,
  solved,
  officialStatus,
  note,
  onBack,
  onPrevious,
  onNext,
  onBookmark,
  onSolved,
  onHint,
  onNote,
  onRetry,
  accountScope,
  accountSlug,
  onLogin,
  selectedSolution,
  onOpenSolution,
}: {
  problem: Problem;
  index: number;
  total: number;
  bookmarked: boolean;
  bookmarkBusy?: boolean;
  bookmarkError?: string;
  solved: boolean;
  officialStatus?: LeetcodeProgress;
  note: string;
  onBack: () => void;
  onPrevious: () => void;
  onNext: () => void;
  onBookmark: () => void;
  onSolved: () => void;
  onHint: () => void;
  onNote: (note: string) => void;
  onRetry: () => void;
  accountScope: string;
  accountSlug?: string;
  onLogin: () => void;
  selectedSolution?: string;
  onOpenSolution: (solution: ProblemSolution) => void;
}) {
  const [tab, setTab] = useState<"description" | "solutions" | "notes">("description");

  return (
    <aside className="problem-panel" aria-label="题目详情">
      <div className="problem-panel-heading">
        <button className="back-to-list" onClick={onBack}>
          <ArrowLeft size={15} /> 题目列表
        </button>
        <div className="problem-navigation">
          <button
            className="icon-button"
            data-tooltip="上一题"
            aria-label="上一题"
            disabled={index === 0}
            onClick={onPrevious}
          >
            <ArrowLeft size={14} />
          </button>
          <span className="problem-index">
            {index + 1} / {total}
          </span>
          <button
            className="icon-button"
            data-tooltip="下一题"
            aria-label="下一题"
            disabled={index === total - 1}
            onClick={onNext}
          >
            <ArrowRight size={14} />
          </button>
        </div>
      </div>
      <div
        className="section-tabs"
        role="tablist"
        aria-label="题目内容"
        onKeyDown={(event) => {
          if (!["ArrowLeft", "ArrowRight", "Home", "End"].includes(event.key))
            return;
          event.preventDefault();
          const tabs = ["description", "solutions", "notes"] as const;
          const next =
            event.key === "Home"
              ? "description"
              : event.key === "End"
                ? "notes"
                : tabs[(tabs.indexOf(tab) + (event.key === "ArrowRight" ? 1 : -1) + tabs.length) % tabs.length];
          setTab(next);
          event.currentTarget
            .querySelector<HTMLButtonElement>(`#problem-${next}-tab`)
            ?.focus();
        }}
      >
        <button
          id="problem-description-tab"
          role="tab"
          aria-selected={tab === "description"}
          tabIndex={tab === "description" ? 0 : -1}
          aria-controls="problem-content"
          className={tab === "description" ? "active" : ""}
          onClick={() => setTab("description")}
        >
          <FileText size={14} />
          题目
        </button>
        <button id="problem-solutions-tab" role="tab"
          aria-selected={tab === "solutions"} tabIndex={tab === "solutions" ? 0 : -1}
          aria-controls="problem-content" className={tab === "solutions" ? "active" : ""}
          onClick={() => setTab("solutions")}><BookOpen size={14} />题解</button>
        <button
          id="problem-notes-tab"
          role="tab"
          aria-selected={tab === "notes"}
          tabIndex={tab === "notes" ? 0 : -1}
          aria-controls="problem-content"
          className={tab === "notes" ? "active" : ""}
          onClick={() => setTab("notes")}
        >
          <Braces size={14} />
          笔记{note && <span className="note-dot" />}
        </button>
      </div>
      <div
        id="problem-content"
        className="problem-panel-content"
        role="tabpanel"
        aria-labelledby={`problem-${tab}-tab`}
      >
        {tab === "description" ? (
          <ProblemDescription
            problem={problem}
            bookmarked={bookmarked}
            bookmarkBusy={bookmarkBusy}
            bookmarkError={bookmarkError}
            solved={solved}
            officialStatus={officialStatus}
            onBookmark={onBookmark}
            onSolved={onSolved}
            onHint={onHint}
            onRetry={onRetry}
          />
        ) : tab === "solutions" ? (
          <ProblemSolutions key={`${problem.slug}:${accountScope}`}
            problemSlug={problem.slug} selectedSlug={selectedSolution} onOpen={onOpenSolution} />
        ) : (
          <ProblemNotes key={`${problem.slug}:${accountScope}`} problemSlug={problem.slug}
            accountSlug={accountSlug} localNote={note} onLocalNote={onNote} onLogin={onLogin} />
        )}
      </div>
    </aside>
  );
}
