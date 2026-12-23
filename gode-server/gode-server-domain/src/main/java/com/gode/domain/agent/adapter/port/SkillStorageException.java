package com.gode.domain.agent.adapter.port;

/** 可向模型报告的本地 Skill 存储失败，不包含文件系统凭据或任意异常堆栈。 */
public final class SkillStorageException extends RuntimeException {
    private final String code;
    public SkillStorageException(String code, String message) { super(message); this.code = code; }
    public String code() { return code; }
}
