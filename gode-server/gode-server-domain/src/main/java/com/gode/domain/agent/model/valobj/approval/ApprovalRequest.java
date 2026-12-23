package com.gode.domain.agent.model.valobj.approval;

import java.util.*;

/** 一次授权仅对应这份不可变工具调用，不授予后续调用权限。 */
public record ApprovalRequest(String id, String callId, String toolName, String arguments, String reason) {
    public ApprovalRequest {
        UUID.fromString(Objects.requireNonNull(id));
        Objects.requireNonNull(callId); Objects.requireNonNull(toolName); Objects.requireNonNull(arguments);
        Objects.requireNonNull(reason);
        if (callId.isBlank() || toolName.isBlank() || reason.isBlank() || reason.length() > 1000)
            throw new IllegalArgumentException("审批请求不完整");
    }
}
