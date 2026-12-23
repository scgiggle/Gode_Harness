package com.gode.domain.workbench.editor.adapter.port;

public final class EditorOperationException extends RuntimeException {
    private final String code;
    public EditorOperationException(String code, String message) {
        super(message);
        this.code = code != null && code.matches("[A-Z][A-Z0-9_]{0,99}") ? code : "EDITOR_OPERATION_FAILED";
    }
    public String code() { return code; }
}
