package com.gode.domain.agent.model.valobj.task;

import java.util.*;

/** 清单项只记录计划状态，不证明业务工具实际执行成功。 */
public record TodoItem(String content, String status) {
    public TodoItem {
        Objects.requireNonNull(content, "content");
        content = content.trim();
        if (content.isEmpty() || content.length() > 300)
            throw new IllegalArgumentException("任务内容需为 1..300 字符");
        if (!Set.of("pending", "in_progress", "completed").contains(Objects.requireNonNull(status, "status")))
            throw new IllegalArgumentException("任务状态错误");
    }

    public static List<TodoItem> snapshot(List<TodoItem> items) {
        List<TodoItem> copy = List.copyOf(items);
        if (copy.size() > 30) throw new IllegalArgumentException("最多 30 项任务");
        Set<String> names = new HashSet<>();
        for (TodoItem item : copy) if (!names.add(item.content()))
            throw new IllegalArgumentException("任务内容不能重复");
        return copy;
    }
}
