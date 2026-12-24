package com.gode.domain.catalog.model;

import java.util.List;
import java.util.Map;

/** Public problem metadata. The slug is the storage key; displayed IDs may contain Chinese text. */
public record CatalogProblem(String id, String slug, String title, String english,
                             String difficulty, boolean paidOnly, List<Tag> tags) {
    public record Tag(String slug, String name) {}
    public record Page(int total, List<CatalogProblem> problems) {}
    public record Snapshot(List<CatalogProblem> problems, String updatedAt) {}
    public record CodeLanguage(String slug, String name) {}
    public record Detail(String slug, String contentHtml, Map<String, String> templates,
                         String sampleTestCase, List<String> hints, boolean available,
                         List<CodeLanguage> languages) {
        public Detail {
            languages = languages == null ? List.of() : List.copyOf(languages);
        }
    }
    public record Status(String service, String state, int fetched, int total, int saved,
                         String updatedAt, String error) {}
}
