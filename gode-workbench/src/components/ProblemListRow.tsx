import { Check, Circle, CircleDot, LockKeyhole, Star } from "lucide-react";
import { difficultyClass, type ProblemId } from "../data/problems";
import type { LeetcodeProgress } from "../lib/useLeetcodeAccount";

export interface ProblemRowState {
  officialStatus?: LeetcodeProgress;
  solved?: boolean;
  bookmarked?: boolean;
  paidOnly?: boolean;
}

/** 题库与官方相似题共用的题目行，状态只负责展示，不参与筛选。 */
export function ProblemListRow({ problem, state = {}, selected = false, onSelect }: {
  problem: { id?: ProblemId; title: string; difficulty: string };
  state?: ProblemRowState;
  selected?: boolean;
  onSelect: () => void;
}) {
  const name = `${problem.id ? `${problem.id}. ` : ""}${problem.title}`;
  const difficulty = problem.difficulty;
  const level = difficulty === "简单" || difficulty === "中等" || difficulty === "困难"
    ? difficultyClass(difficulty) : "";
  const label = [name, difficulty, state.paidOnly && "付费题"].filter(Boolean).join(" · ");
  return <button className={`problem-row${selected ? " selected" : ""}`}
    data-tooltip={label} aria-label={label} aria-current={selected ? "page" : undefined}
    onClick={onSelect}>
    {state.officialStatus === "ac" ? <Check className="solved-icon" size={13} aria-label="力扣已通过" />
      : state.officialStatus === "notac" ? <CircleDot className="attempted-icon" size={12} aria-label="力扣已尝试" />
      : state.solved ? <Check className="local-solved-icon" size={13} aria-label="本地已掌握" />
      : <Circle className="unsolved-icon" size={9} aria-label="未完成" />}
    <span className="problem-name">
      {problem.id && <><span className="problem-number">{problem.id}.</span>{" "}</>}
      {problem.title}
    </span>
    {state.paidOnly && <LockKeyhole size={10} className="paid-icon" aria-label="付费题" />}
    {state.bookmarked && <Star size={10} className="bookmark-icon" aria-label="已收藏" />}
    {level && <span className={`difficulty-dot ${level}`} aria-label={difficulty} />}
  </button>;
}
