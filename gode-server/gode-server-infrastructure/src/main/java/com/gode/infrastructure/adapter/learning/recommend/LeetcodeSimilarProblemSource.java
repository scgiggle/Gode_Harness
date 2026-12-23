package com.gode.infrastructure.adapter.learning.recommend;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gode.domain.learning.recommend.adapter.port.ISimilarProblemSource;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;

/** 只读公开接口，无 Cookie；保留官方名称、难度及顺序，失败向上报告。 */
public final class LeetcodeSimilarProblemSource implements ISimilarProblemSource {
    private record Cached(long expires, List<SimilarProblem> problems) {}
    private final Map<String,Cached> cache = new LinkedHashMap<>();
    private final ObjectMapper json;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build();
    public LeetcodeSimilarProblemSource(ObjectMapper json) { this.json = json; }
    public List<SimilarProblem> similar(String slug) throws Exception {
        synchronized (cache) { var hit = cache.get(slug); if (hit != null && hit.expires() > System.currentTimeMillis()) return hit.problems(); }
        var request = HttpRequest.newBuilder(URI.create("https://leetcode.cn/graphql/"))
                .timeout(Duration.ofSeconds(8)).header("Content-Type", "application/json")
                .header("Referer", "https://leetcode.cn/problems/" + slug + "/")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(Map.of(
                        "query", "query($slug:String!){question(titleSlug:$slug){similarQuestions}}", "variables", Map.of("slug", slug))))).build();
        // ofString 使用整个请求的超时；接口只查询相似题字段，不下载详情。
        var response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200 || response.body().length() > 200000) throw new IllegalStateException("相似题暂不可用");
        var root = json.readTree(response.body());
        if (root.has("errors") || !root.path("data").path("question").isObject()) throw new IllegalStateException("相似题返回异常");
        var field = root.path("data").path("question").path("similarQuestions");
        var rows = field.isTextual() ? json.readTree(field.textValue()) : field;
        if (rows == null || !rows.isArray()) throw new IllegalStateException("相似题返回异常");
        var problems = new LinkedHashMap<String, SimilarProblem>();
        for (var row : rows) {
            String titleSlug = row.path("titleSlug").asText();
            if (!titleSlug.matches("[a-zA-Z0-9-]{1,180}")) throw new IllegalStateException("相似题返回异常");
            String title = row.path("translatedTitle").asText("");
            if (title.isBlank()) title = row.path("title").asText(titleSlug);
            String difficulty = switch (row.path("difficulty").asText("")) {
                case "Easy" -> "简单";
                case "Medium" -> "中等";
                case "Hard" -> "困难";
                default -> row.path("difficulty").asText("");
            };
            problems.putIfAbsent(titleSlug, new SimilarProblem(titleSlug, title, difficulty));
        }
        var result = List.copyOf(problems.values());
        synchronized (cache) {
            if (cache.size() >= 128) cache.remove(cache.keySet().iterator().next());
            cache.put(slug, new Cached(System.currentTimeMillis() + 3600000, result));
        }
        return result;
    }
}
