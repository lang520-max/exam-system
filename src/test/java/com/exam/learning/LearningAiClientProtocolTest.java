package com.exam.learning;

import com.exam.learning.ai.LearningAiClient;
import com.exam.learning.ai.LearningAiProperties;
import com.exam.learning.ai.OpenAiCompatibleClient;
import com.sun.net.httpserver.HttpServer;
import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.*;

class LearningAiClientProtocolTest {
    @Test
    void actualHttpProtocolClassifiesFailuresAndNeverRetries() throws Exception {
        AtomicInteger count = new AtomicInteger();
        AtomicInteger status = new AtomicInteger(200);
        String[] body = {"{\"choices\":[{\"message\":{\"content\":\"简短说明\"}}],\"usage\":{\"prompt_tokens\":12,\"completion_tokens\":7}}"};
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            count.incrementAndGet();
            String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            assertThat(request).contains("\"max_tokens\":256", "\"stream\":false");
            assertThat(exchange.getRequestHeaders().getFirst("Authorization")).isEqualTo("Bearer test-only");
            byte[] bytes = body[0].getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status.get(), bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try {
            LearningAiProperties p = new LearningAiProperties();
            p.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/v1");
            p.setApiKey("test-only"); p.setModel("fake");
            var client = new OpenAiCompatibleClient(p);
            var prompt = new LearningAiClient.Prompt("system", "user", "fake", 256);
            var result = client.complete(prompt);
            assertThat(result.text()).isEqualTo("简短说明");
            assertThat(result.promptTokens()).isEqualTo(12);
            assertThat(result.completionTokens()).isEqualTo(7);
            int[] statuses = {401, 429, 500};
            String[] codes = {"AUTH_FAILED", "UPSTREAM_RATE_LIMIT", "UPSTREAM_ERROR"};
            for (int i = 0; i < statuses.length; i++) {
                status.set(statuses[i]);
                final int index = i;
                assertThatThrownBy(() -> client.complete(prompt)).isInstanceOfSatisfying(
                        LearningAiClient.LearningAiException.class, e -> {
                            assertThat(e.code()).isEqualTo(codes[index]);
                            assertThat(e.uncertain()).isEqualTo(statuses[index] >= 500);
                        });
            }
            status.set(200); body[0] = "{invalid-json";
            assertThatThrownBy(() -> client.complete(prompt)).isInstanceOfSatisfying(
                    LearningAiClient.LearningAiException.class, e -> assertThat(e.code()).isEqualTo("BAD_RESPONSE"));
            assertThat(count.get()).isEqualTo(5);
        } finally { server.stop(0); }
    }

    @Test
    void invalidLimitsCannotSilentlyDisableCostControls() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            LearningAiProperties p = new LearningAiProperties();
            assertThat(factory.getValidator().validate(p)).isEmpty();
            p.setDailyCallLimit(0); p.setMinuteCallLimit(-1); p.setTimeoutSeconds(0);
            assertThat(factory.getValidator().validate(p)).hasSize(3);
        }
    }
}
