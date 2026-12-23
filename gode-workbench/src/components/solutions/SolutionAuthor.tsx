import { useEffect, useState } from "react";
import { BadgeCheck } from "lucide-react";
import type { ProblemSolution } from "../../lib/useProblemSolutions";
import { leetcodeImageUrl } from "../../lib/solutions/media";

export function SolutionAvatar({ author }: { author: ProblemSolution["author"] }) {
  const [failed, setFailed] = useState(false);
  const src = leetcodeImageUrl(author.avatar);
  useEffect(() => { setFailed(false); }, [src]);
  const tone = Array.from(author.slug || author.name).reduce((sum, c) => sum + c.codePointAt(0)!, 0) % 5;
  return <span className={`solution-avatar tone-${tone}`} aria-hidden="true">
    {src && !failed ? <img src={src} alt="" loading="lazy" referrerPolicy="no-referrer" onError={() => setFailed(true)} />
      : author.name.slice(0, 1).toUpperCase()}
  </span>;
}
export function SolutionAuthor({ author }: { author: ProblemSolution["author"] }) {
  return <span className="solution-author"><SolutionAvatar author={author} />
    <span className="solution-author-name">{author.name}</span>
    {author.slug === "leetcode-solution" && <BadgeCheck className="solution-official" size={13} aria-label="力扣官方" />}
  </span>;
}
