import { useState } from "react";
import { Check, ChevronRight, Circle, CircleDot, ListChecks } from "lucide-react";
import type { TodoItem } from "../../lib/chat/interaction";

export function TaskChecklist({ todos }: { todos: TodoItem[] }) {
  const [open, setOpen] = useState(true);
  if (!todos.length) return null;
  const completed = todos.filter(item => item.status === "completed").length;
  if (completed === todos.length) return null;
  return (
    <details className="task-checklist" open={open} onToggle={event => setOpen(event.currentTarget.open)}>
      <summary><ChevronRight size={12} className="task-chevron" /><ListChecks size={14} />
        <span>任务清单</span><small>{completed} / {todos.length}</small>
      </summary>
      <ol>{todos.map(item => {
        const Icon = item.status === "completed" ? Check : item.status === "in_progress" ? CircleDot : Circle;
        return <li key={item.content} className={item.status}>
          <Icon size={13} aria-label={item.status === "completed" ? "已完成" : item.status === "in_progress" ? "进行中" : "待处理"} />
          <span>{item.content}</span>
        </li>;
      })}</ol>
    </details>
  );
}
