package com.gode.infrastructure.adapter.llm.plugin;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gode.domain.agent.model.valobj.llm.*;
import com.gode.domain.agent.service.runtime.agent.AgentRegistry;
import com.gode.domain.agent.service.runtime.cancel.CancellationSource;
import com.gode.domain.agent.service.runtime.context.ModelContextRegistry;
import com.gode.domain.agent.service.runtime.llm.LlmStreamSubscriber;
import com.gode.domain.agent.service.runtime.plugin.PluginManager;
import com.gode.domain.agent.service.runtime.plugin.service.*;
import com.gode.domain.agent.service.runtime.tool.*;
import com.gode.domain.agent.service.runtime.tool.intercept.ToolInterceptorRegistry;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class ChatCompletionsModelPluginTest {
    @Test void suppliesDiscoveryAndStreamingThenRejectsStaleFactoryAfterStop() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", exchange -> {
            assertEquals("Bearer fake-local-key", exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] body = "{\"data\":[{\"id\":\"z\"},{\"id\":\"a\"},{\"id\":\"a\"}]}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (var output = exchange.getResponseBody()) { output.write(body); }
        });
        server.createContext("/v1/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            String sse = "data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"OK\"}}]}\n\n"
                    + "data: {\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n"
                    + "data: [DONE]\n\n";
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream"); exchange.sendResponseHeaders(200, 0);
            try (var output = exchange.getResponseBody()) { output.write(sse.getBytes(StandardCharsets.UTF_8)); }
        });
        server.start();
        var services = new HarnessServices();
        try (var manager = new PluginManager(new InMemoryToolRegistry(), new ToolExecutionListenerRegistry(),
                new ToolInterceptorRegistry(), new ModelContextRegistry(), new AgentRegistry(), services)) {
            manager.start(new ChatCompletionsModelPlugin(new ObjectMapper(), 2));
            var factory = services.require(RuntimeServices.MODEL);
            String endpoint = factory.normalizeEndpoint("http://127.0.0.1:" + server.getAddress().getPort());
            assertTrue(endpoint.endsWith("/v1/chat/completions"));
            var options = new LlmRuntimeOptions(new LlmConnectionOptions(URI.create(endpoint), "fake-local-key",
                    Duration.ofSeconds(2), Duration.ofSeconds(3), Duration.ofSeconds(3)), "max_tokens", false, false, false);
            assertEquals(List.of("a", "z"), factory.models(options));
            assertFalse(options.toString().contains("fake-local-key"));
            var runtime = factory.create(options);
            var request = new GenerateOptions(factory.provider(), "test", null,
                    List.of(new Message.User("user", List.of(new TextBlock("hello")), new MessageSource.User())),
                    List.of(), null, 128, List.of(), null);
            var cancellation = new CancellationSource();
            var subscriber = new LlmStreamSubscriber(cancellation.token());
            subscriber.subscribeTo(runtime.stream(request, cancellation.token()));
            var result = subscriber.result().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertEquals(List.of(new TextBlock("OK")), result.content());
            manager.stop("chat-completions");
            assertThrows(IllegalStateException.class, () -> services.require(RuntimeServices.MODEL));
            assertThrows(IllegalStateException.class, () -> factory.create(options));
            assertThrows(IllegalStateException.class, () -> runtime.stream(request, cancellation.token()));
        } finally { server.stop(0); }
    }
}
