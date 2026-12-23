package com.gode.domain.learning.notes.adapter.port;

import java.util.Set;

/** 跨桌面边界保留的结算分类；不携带登录凭据。 */
public final class NotesOperationException extends IllegalArgumentException {
    private final String code;
    public NotesOperationException(String code, String message) {
        super(message);
        this.code = Set.of("TOOL_OUTCOME_UNKNOWN", "TOOL_ABORTED", "TOOL_TIMEOUT", "NOTES_OPERATION_FAILED")
                .contains(code == null ? "" : code) ? code : "NOTES_OPERATION_FAILED";
    }
    public String code() { return code; }
}
