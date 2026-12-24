package com.gode.infrastructure.adapter.catalog;

import com.fasterxml.jackson.databind.*;
import com.gode.domain.catalog.model.CatalogProblem;
import com.gode.domain.catalog.model.CatalogProblem.*;
import com.gode.domain.catalog.port.ProblemCatalogSource;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;

public final class LeetcodeCatalogSource implements ProblemCatalogSource {
    private final ObjectMapper json;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private static final String INDEX = """
        query catalog($skip:Int,$limit:Int) {
          problemsetQuestionList(categorySlug:"",skip:$skip,limit:$limit,filters:{}) {
            total questions { frontendQuestionId title titleCn titleSlug difficulty paidOnly
              topicTags { name nameTranslated slug } }
          }
        }
        """;
    private static final String DETAIL = """
        query detail($slug:String!) { question(titleSlug:$slug) {
          titleSlug content translatedContent sampleTestCase hints codeSnippets { lang langSlug code }
        } }
        """;
    public LeetcodeCatalogSource(ObjectMapper json) { this.json = json; }
    private JsonNode request(String query, Map<String, Object> variables) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("https://leetcode.cn/graphql/"))
                .timeout(Duration.ofSeconds(25)).header("Content-Type", "application/json")
                .header("Referer", "https://leetcode.cn/problemset/")
                .header("User-Agent", "Gode-Harness/0.1")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(Map.of("query", query, "variables", variables)))).build();
        for (int attempt = 0; ; attempt++) {
            HttpResponse<String> response;
            try { response = http.send(request, HttpResponse.BodyHandlers.ofString()); }
            catch (java.io.IOException error) {
                if (attempt >= 2) throw error;
                Thread.sleep(1000L * (attempt + 1));
                continue;
            }
            int code = response.statusCode();
            if ((code == 429 || code >= 500) && attempt < 2) { Thread.sleep(2000L * (attempt + 1)); continue; }
            if (code != 200) throw new IllegalStateException("力扣接口 HTTP " + code);
            JsonNode root = json.readTree(response.body());
            if (root.hasNonNull("errors")) throw new IllegalStateException("力扣接口字段发生变化或内容不可访问");
            if (!root.path("data").isObject()) throw new IllegalStateException("力扣接口返回数据异常");
            return root.path("data");
        }
    }
    @Override public Page fetchPage(int skip, int limit) throws Exception {
        JsonNode page = request(INDEX, Map.of("skip", skip, "limit", limit)).path("problemsetQuestionList");
        if (!page.path("questions").isArray() || !page.path("total").canConvertToInt()) throw new IllegalStateException("力扣目录字段异常");
        List<CatalogProblem> problems = new ArrayList<>();
        for (JsonNode node : page.path("questions")) {
            String slug = node.path("titleSlug").asText();
            String id = node.path("frontendQuestionId").asText();
            if (slug.isBlank() || id.isBlank() || node.path("title").asText().isBlank()) throw new IllegalStateException("力扣目录缺少题号或标题");
            List<Tag> tags = new ArrayList<>();
            for (JsonNode tag : node.path("topicTags")) tags.add(new Tag(tag.path("slug").asText(), text(tag, "nameTranslated", "name")));
            String difficulty = switch (node.path("difficulty").asText().toUpperCase(Locale.ROOT)) {
                case "EASY" -> "简单"; case "MEDIUM" -> "中等"; case "HARD" -> "困难";
                default -> throw new IllegalStateException("未知题目难度");
            };
            problems.add(new CatalogProblem(id, slug, text(node, "titleCn", "title"), node.path("title").asText(), difficulty, node.path("paidOnly").asBoolean(), List.copyOf(tags)));
        }
        return new Page(page.path("total").asInt(), List.copyOf(problems));
    }
    private static String text(JsonNode node, String preferred, String fallback) {
        String value = node.path(preferred).asText("");
        return value.isBlank() ? node.path(fallback).asText("") : value;
    }
    @Override public Detail fetchDetail(String slug) throws Exception {
        JsonNode node = request(DETAIL, Map.of("slug", slug)).path("question");
        return decodeDetail(slug, node);
    }
    static Detail decodeDetail(String slug, JsonNode node) {
        if (!node.isObject()) throw new NoSuchElementException("题目不存在或不可访问");
        Map<String, String> templates = new LinkedHashMap<>();
        List<CodeLanguage> languages = new ArrayList<>();
        for (JsonNode code : node.path("codeSnippets")) {
            String language = code.path("langSlug").asText();
            if (!language.matches("[a-z][a-z0-9_+\\-]{0,49}") || !code.path("code").isTextual()
                    || templates.containsKey(language)) continue;
            templates.put(language, code.path("code").asText());
            languages.add(new CodeLanguage(language, text(code, "lang", "langSlug")));
        }
        List<String> hints = new ArrayList<>();
        for (JsonNode hint : node.path("hints")) hints.add(hint.asText());
        String content = text(node, "translatedContent", "content");
        return new Detail(slug, content, Collections.unmodifiableMap(templates), node.path("sampleTestCase").asText(""), List.copyOf(hints), !content.isBlank(), languages);
    }
}
