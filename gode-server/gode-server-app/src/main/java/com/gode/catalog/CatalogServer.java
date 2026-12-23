package com.gode.catalog;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gode.domain.catalog.service.ProblemCatalogService;
import com.gode.infrastructure.adapter.catalog.*;
import com.sun.net.httpserver.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;

/** 由 Application 装配的本机题库服务。 */
public final class CatalogServer implements AutoCloseable {
    private final HttpServer server;
    private final ProblemCatalogService service;
    private final ExecutorService workers = Executors.newFixedThreadPool(6);

    public CatalogServer(Path directory, int port, ObjectMapper json) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 32);
        try {
            service = new ProblemCatalogService(new LeetcodeCatalogSource(json), new H2ProblemCatalogStore(directory, json));
        } catch (Exception failure) {
            server.stop(0); workers.shutdownNow(); throw failure;
        }
        server.setExecutor(workers);
        server.createContext("/api/catalog/", exchange -> {
            try {
                String origin = exchange.getRequestHeaders().getFirst("Origin");
                if (origin != null && !origin.equals("gode://workbench") && !origin.matches("http://(127\\.0\\.0\\.1|localhost):[0-9]+")) {
                    send(exchange, json, 403, Map.of("error", "不允许的请求来源")); return;
                }
                String path = exchange.getRequestURI().getPath();
                String method = exchange.getRequestMethod();
                Map<String, String> query = query(exchange.getRequestURI().getRawQuery());
                Object result;
                if (path.equals("/api/catalog/status") && method.equals("GET")) result = service.status();
                else if (path.equals("/api/catalog/sync") && method.equals("POST")) result = service.sync();
                else if (path.equals("/api/catalog/problems") && method.equals("GET")) {
                    int skip = Math.max(0, Integer.parseInt(query.getOrDefault("skip", "0")));
                    int limit = Math.min(500, Math.max(1, Integer.parseInt(query.getOrDefault("limit", "500"))));
                    var all = service.problems();
                    int start = Math.min(skip, all.size());
                    result = Map.of("total", all.size(), "problems", all.subList(start, Math.min(start + limit, all.size())), "updatedAt", Optional.ofNullable(service.status().updatedAt()).orElse(""));
                } else if (path.equals("/api/catalog/detail") && method.equals("GET")) result = service.detail(query.getOrDefault("slug", ""));
                else { send(exchange, json, 404, Map.of("error", "接口不存在")); return; }
                send(exchange, json, 200, result);
            } catch (IllegalArgumentException e) { send(exchange, json, 400, Map.of("error", e.getMessage())); }
            catch (NoSuchElementException e) { send(exchange, json, 404, Map.of("error", e.getMessage())); }
            catch (Exception e) { send(exchange, json, 502, Map.of("error", Optional.ofNullable(e.getMessage()).orElse("题库请求失败"))); }
            finally { exchange.close(); }
        });
        System.out.println("[catalog] http://127.0.0.1:" + port + " 数据目录：" + directory.toAbsolutePath());
    }
    public void start() { server.start(); }
    public int port() { return server.getAddress().getPort(); }
    public java.util.List<com.gode.domain.catalog.model.CatalogProblem> problems() { return service.problems(); }
    @Override public void close() { server.stop(0); service.close(); workers.shutdownNow(); }
    private static Map<String, String> query(String raw) {
        Map<String, String> result = new HashMap<>();
        if (raw != null) for (String pair : raw.split("&")) {
            String[] parts = pair.split("=", 2);
            result.put(URLDecoder.decode(parts[0], StandardCharsets.UTF_8), parts.length > 1 ? URLDecoder.decode(parts[1], StandardCharsets.UTF_8) : "");
        }
        return result;
    }
    private static void send(HttpExchange exchange, ObjectMapper json, int code, Object body) throws java.io.IOException {
        byte[] data = json.writeValueAsBytes(body);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(code, data.length);
        exchange.getResponseBody().write(data);
    }
}
