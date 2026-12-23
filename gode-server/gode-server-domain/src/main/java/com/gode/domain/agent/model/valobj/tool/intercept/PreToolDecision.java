package com.gode.domain.agent.model.valobj.tool.intercept;

import java.util.Objects;

/** 执行前决策。Ask 在未接通审批服务时明确拒绝，绝不默认放行。 */
public sealed interface PreToolDecision {
    record Allow() implements PreToolDecision {}
    record Deny(String reason) implements PreToolDecision {
        public Deny { requireReason(reason); }
    }
    record Cancel() implements PreToolDecision {}
    record Ask(String reason) implements PreToolDecision {
        public Ask { requireReason(reason); }
    }

    static PreToolDecision allow() { return new Allow(); }
    static PreToolDecision deny(String reason) { return new Deny(reason); }
    static PreToolDecision cancel() { return new Cancel(); }
    static PreToolDecision ask(String reason) { return new Ask(reason); }

    private static void requireReason(String reason) {
        Objects.requireNonNull(reason, "reason");
        if (reason.isBlank()) throw new IllegalArgumentException("Decision reason must not be blank");
    }
}
