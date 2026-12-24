package com.gode.infrastructure.adapter.catalog;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gode.domain.catalog.model.CatalogProblem.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class CatalogLanguagesTest {
    @TempDir Path root;
    final ObjectMapper json = new ObjectMapper();

    @Test void decoderRetainsOfficialLanguageOrderNamesAndExactTemplates() throws Exception {
        var node = json.readTree("""
                {"titleSlug":"two-sum","content":"public","codeSnippets":[
                  {"lang":"C++","langSlug":"cpp","code":"class Solution {};"},
                  {"lang":"Python3","langSlug":"python3","code":"class Solution:"},
                  {"lang":"Python","langSlug":"python","code":"class Solution(object):"},
                  {"lang":"Future Language","langSlug":"future-lang","code":""},
                  {"lang":"Ignored duplicate","langSlug":"cpp","code":"wrong"},
                  {"lang":"Bad","langSlug":"../private","code":"invalid"}]}
                """);
        var detail = LeetcodeCatalogSource.decodeDetail("two-sum", node);
        assertEquals(List.of("cpp", "python3", "python", "future-lang"), detail.languages().stream().map(CodeLanguage::slug).toList());
        assertEquals("Future Language", detail.languages().get(3).name());
        assertEquals("class Solution {};", detail.templates().get("cpp"));
        assertEquals("class Solution(object):", detail.templates().get("python"));
        assertEquals("", detail.templates().get("future-lang"));
    }

    @Test void officialNamesTemplatesAndEmptySqlTemplateSurviveDatabaseReopen() throws Exception {
        var detail = new Detail("two-sum", "题目", Map.of("cpp", "class Solution {};", "python3", "class Solution:", "python", "class Solution(object):", "mysql", ""),
                "sample", List.of(), true, List.of(new CodeLanguage("cpp", "C++"), new CodeLanguage("python3", "Python3"), new CodeLanguage("python", "Python"), new CodeLanguage("mysql", "MySQL")));
        new H2ProblemCatalogStore(root, json).saveDetail(detail);
        var reopened = new H2ProblemCatalogStore(root, json).findDetail("two-sum").orElseThrow();
        assertEquals(detail, reopened);
        assertNotEquals(reopened.templates().get("python3"), reopened.templates().get("python"));
        assertTrue(reopened.templates().containsKey("mysql"));
    }

    @Test void oldDatabasePayloadWithoutLanguageMetadataRemainsReadable() throws Exception {
        new H2ProblemCatalogStore(root, json);
        String legacy = """
                {"slug":"old","contentHtml":"public","templates":{"cpp":"cpp","python3":"py3","python":"py2"},
                 "sampleTestCase":"","hints":[],"available":true}
                """;
        String url = "jdbc:h2:file:" + root.resolve("leetcode").toAbsolutePath().toString().replace('\\', '/') + ";DB_CLOSE_ON_EXIT=FALSE";
        try (var db = DriverManager.getConnection(url, "sa", ""); var statement = db.prepareStatement("INSERT INTO catalog_detail(slug,payload,cached_at) VALUES(?,?,?)")) {
            statement.setString(1, "old"); statement.setString(2, legacy); statement.setLong(3, System.currentTimeMillis()); statement.executeUpdate();
        }
        var loaded = new H2ProblemCatalogStore(root, json).findDetail("old").orElseThrow();
        assertEquals(List.of(), loaded.languages());
        assertEquals(Map.of("cpp", "cpp", "python3", "py3", "python", "py2"), loaded.templates());
    }
}
