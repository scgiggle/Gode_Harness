package com.gode.infrastructure.adapter.session.query;

import java.util.regex.Pattern;

/** FTS5 unicode61 的中文适配：中日韩字符逐字成词，英文保持原有单词；查询仍是字面连续词组。 */
final class HistorySearchText {
    private HistorySearchText() {}

    static String indexed(String text) {
        StringBuilder out = new StringBuilder();
        text.codePoints().forEach(cp -> {
            var script = Character.UnicodeScript.of(cp);
            if (script == Character.UnicodeScript.HAN || script == Character.UnicodeScript.HIRAGANA
                    || script == Character.UnicodeScript.KATAKANA || script == Character.UnicodeScript.HANGUL) {
                out.append(' ').appendCodePoint(cp).append(' ');
            } else out.appendCodePoint(cp);
        });
        return out.toString();
    }

    static String phrase(String query) {
        String clean = query == null ? "" : query.strip().replaceAll("\\s+", " ");
        if (clean.isBlank() || clean.codePointCount(0, clean.length()) > 200 || clean.indexOf('\0') >= 0
                || clean.codePoints().noneMatch(Character::isLetterOrDigit))
            throw new IllegalArgumentException("Expected a literal search phrase");
        // 引号、OR、NEAR、* 等均作为用户数据，而非 FTS 运算符。
        return "\"" + indexed(clean).replace("\"", "\"\"") + "\"";
    }

    static String compact(String text, int max) {
        String clean = text.replaceAll("\\s+", " ").strip();
        return clean.codePointCount(0, clean.length()) <= max ? clean
                : clean.substring(0, clean.offsetByCodePoints(0, max)) + "…";
    }

    static String excerpt(String text, String query) {
        String clean = text.replaceAll("\\s+", " ").strip();
        var match = Pattern.compile(Pattern.quote(query.strip().replaceAll("\\s+", " ")),
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(clean);
        int hit = match.find() ? clean.codePointCount(0, match.start()) : 0;
        int start = Math.max(0, hit - 60), count = clean.codePointCount(0, clean.length());
        int end = Math.min(count, start + 240);
        return (start > 0 ? "…" : "") + clean.substring(clean.offsetByCodePoints(0, start), clean.offsetByCodePoints(0, end))
                + (end < count ? "…" : "");
    }
}
