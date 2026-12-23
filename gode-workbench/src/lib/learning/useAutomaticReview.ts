import { useEffect, useRef, useState } from "react";
import type { ProblemSummary } from "../../data/problems";
import type { SubmissionState } from "../useLeetcodeSubmission";
import { writeStored } from "../storage";
import { learningError } from "./useMistakeBook";
import type { MistakeDraft } from "./types";

export interface AutomaticReview {
  owner: string; submissionId: string; state: "loading" | "ready" | "error";
  draft?: MistakeDraft; error?: string;
}

/** 判题失败后后台生成草稿；每次真实提交只触发一次，保存仍由用户确认。 */
export function useAutomaticReview(owner: string, entries: Record<string, SubmissionState>, problems: ProblemSummary[]) {
  const [reviews, setReviews] = useState<Record<string, AutomaticReview>>({});
  const generation = useRef(0), seen = useRef(new Set<string>());
  const latest = useRef({ owner, entries, problems }); latest.current = { owner, entries, problems };
  useEffect(() => {
    generation.current++; seen.current.clear(); setReviews({});
    return () => { generation.current++; };
  }, [owner]);
  async function generate(slug: string) {
    const { owner: account, entries: states, problems: catalog } = latest.current;
    const entry = states[`submit:${slug}`], problem = entry?.problemSnapshot ?? catalog.find(p => p.slug === slug);
    const result = entry?.result, ticket = entry?.ticket;
    if (!window.godeDesktop?.learningCoach || !problem || !ticket || !result || !entry.submittedCode
      || entry.phase !== "done" || result.accepted || ![11, 12, 13, 14, 15, 20].includes(result.statusCode)
      || account !== `leetcode:${ticket.accountSlug}`) return;
    const epoch = generation.current, key = account + ":" + ticket.submissionId;
    if (seen.current.has(key)) return;
    seen.current.add(key);
    const draft: MistakeDraft = {
      problemSlug: slug, problemId: String(problem.id), title: problem.title, difficulty: problem.difficulty, tags: [...problem.tags],
      errorSummary: result.status, failReason: result.error, analysis: "", actionPlan: "",
      failCase: ["判题结果：" + result.status, result.error && "错误：" + result.error, result.input && "输入：" + result.input,
        result.output && "实际输出：" + result.output, result.expected && "预期输出：" + result.expected].filter(Boolean).join("\n"),
      code: entry.submittedCode, language: ticket.language, submissionId: ticket.submissionId,
    };
    const base = { owner: account, submissionId: ticket.submissionId };
    const valid = () => epoch === generation.current && latest.current.owner === account
      && latest.current.entries[`submit:${slug}`]?.ticket?.submissionId === ticket.submissionId;
    setReviews(old => ({ ...old, [slug]: { ...base, state: "loading" } }));
    try {
      const snapshot = entry.problemSnapshot;
      const description = snapshot?.contentHtml ? new DOMParser().parseFromString(snapshot.contentHtml, "text/html").body.textContent || "" : snapshot?.description.join("\n") || "";
      const response = await window.godeDesktop.learningCoach("review", { owner: account, draft, statusCode: result.statusCode, description: description.slice(0, 30000) });
      if (!valid()) return;
      // 已有未保存的手工草稿不被后台任务覆盖；自动草稿单独保存。
      if (!writeStored(`learning.auto-review.${account}.${slug}`, response)) throw new Error("复盘草稿未能保存，请检查本地磁盘");
      setReviews(old => ({ ...old, [slug]: { ...base, state: "ready", draft: response } }));
    } catch (cause) {
      if (valid()) setReviews(old => ({ ...old, [slug]: { ...base, state: "error", error: learningError(cause) } }));
    }
  }
  useEffect(() => {
    for (const [key, entry] of Object.entries(entries)) if (key.startsWith("submit:") && entry.phase === "done") void generate(key.slice(7));
  }, [entries, owner, problems]);
  return {
    get: (slug: string) => reviews[slug]?.owner === owner && reviews[slug].submissionId === entries[`submit:${slug}`]?.ticket?.submissionId ? reviews[slug] : undefined,
    retry: (slug: string) => {
      const id = latest.current.entries[`submit:${slug}`]?.ticket?.submissionId;
      if (id) seen.current.delete(owner + ":" + id);
      void generate(slug);
    },
  };
}
