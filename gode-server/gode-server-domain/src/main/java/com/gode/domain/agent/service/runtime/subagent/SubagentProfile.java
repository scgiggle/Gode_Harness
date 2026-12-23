package com.gode.domain.agent.service.runtime.subagent;

import java.util.*;

/** Host-owned preset: the model selects a name, never supplies its own permissions or system prompt. */
public record SubagentProfile(String id, String prompt, Set<String> tools, int maxSteps) {
    public SubagentProfile {
        if (Objects.requireNonNull(id).isBlank() || Objects.requireNonNull(prompt).isBlank())
            throw new IllegalArgumentException("Subagent profile requires id and prompt");
        tools = Set.copyOf(tools);
        if (maxSteps < 1 || maxSteps > 64) throw new IllegalArgumentException("Child maxSteps must be 1..64");
    }
    public static List<SubagentProfile> defaults() {
        Set<String> readTools = Set.of("skill", "read_skill_resource", "practice_recommend", "read_tool_result", "subagent", "fork_agent");
        return List.of(
                new SubagentProfile("correctness", "检查算法正确性、边界条件和反例。给出依据，不修改代码，不声称运行了未执行的测试。", readTools, 12),
                new SubagentProfile("complexity", "分析时间和空间复杂度，说明最坏情况、隐含开销和改进方向。不修改代码。", readTools, 12),
                new SubagentProfile("test-cases", "设计最小反例和有区分度的测试用例，给出预期输出及理由。不声称已经执行。", readTools, 12));
    }
}
