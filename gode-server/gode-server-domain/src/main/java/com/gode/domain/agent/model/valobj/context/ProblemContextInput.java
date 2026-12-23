package com.gode.domain.agent.model.valobj.context;

import java.util.Objects;

/** 本条用户消息提交的桌面快照；null problem 明确表示当前没有选择题目。 */
public record ProblemContextInput(Problem problem, boolean includeCode, Code code) {
    public ProblemContextInput {
        if (includeCode && (problem == null || code == null))
            throw new IllegalArgumentException("附带代码需要题目和代码快照");
        if (!includeCode && code != null) throw new IllegalArgumentException("未勾选附带代码时不能提交代码");
        int length = (problem == null ? 0 : problem.text().length() + problem.slug().length())
                + (code == null ? 0 : code.text().length() + code.language().length());
        if (length > 180000) throw new IllegalArgumentException("题目和代码过长");
    }
    public record Problem(String slug, String text) {
        public Problem {
            Objects.requireNonNull(slug); Objects.requireNonNull(text);
            if (slug.isBlank() || slug.length() > 200 || text.isBlank())
                throw new IllegalArgumentException("题目标识和内容不能为空");
        }
    }
    public record Code(String language, String text) {
        public Code {
            Objects.requireNonNull(language); Objects.requireNonNull(text);
            if (language.isBlank() || language.length() > 50) throw new IllegalArgumentException("代码语言无效");
        }
    }
    public String problemText() { return problem == null ? null : "当前题目标识：" + problem.slug() + "\n" + problem.text(); }
    public String codeText() { return code == null ? null : "当前代码（" + code.language() + "）：\n" + code.text(); }
    public static String hash(String text) {
        if (text == null) return null;
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
