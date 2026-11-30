package com.exam.learning.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * OpenAI 兼容协议（{@code /chat/completions}）的实现。
 *
 * <p>只发一次请求，<b>没有任何自动重试</b>：讲解是按次计费的外部调用，
 * 自动重试会在超时/限流时把费用翻倍，而用户看到的仍是一次失败。</p>
 *
 * <p>失败分类（决定落库是 FAILED 还是 UNKNOWN）：</p>
 * <ul>
 *   <li>连不上（{@link ConnectException}）：请求根本没发出去 → FAILED，可以安全地再试；</li>
 *   <li>超时 / 读响应时断线 / 5xx：请求可能已被处理 → UNKNOWN，不自动重试；</li>
 *   <li>4xx（含 401、429）：供应商明确拒绝 → FAILED；</li>
 *   <li>响应结构不对：FAILED（供应商已返回，不再重复扣费）。</li>
 * </ul>
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "learning.ai.enabled", havingValue = "true")
public class OpenAiCompatibleClient implements LearningAiClient {

    private final LearningAiProperties properties;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final HttpClient httpClient;

    public OpenAiCompatibleClient(LearningAiProperties properties) {
        this.properties = properties;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(Math.min(10, properties.getTimeoutSeconds())))
                .build();
    }

    @Override
    public Completion complete(Prompt prompt) {
        String url = trimTrailingSlash(properties.getBaseUrl()) + "/chat/completions";
        String body = buildBody(prompt);

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(properties.getTimeoutSeconds()))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + properties.getApiKey())
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();

        HttpResponse<String> response;
        try {
            response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (HttpTimeoutException e) {
            // 请求已经发出去了，只是没等到响应：可能已经计费
            throw new LearningAiException("TIMEOUT", "AI 服务响应超时", true, e);
        } catch (ConnectException e) {
            throw new LearningAiException("CONNECT_FAILED", "无法连接 AI 服务", false, e);
        } catch (IOException e) {
            throw new LearningAiException("NETWORK_ERROR", "AI 服务连接中断", true, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LearningAiException("INTERRUPTED", "AI 调用被中断", true, e);
        }

        int status = response.statusCode();
        if (status == 401 || status == 403) {
            throw new LearningAiException("AUTH_FAILED", "AI 服务认证失败", false, null);
        }
        if (status == 429) {
            throw new LearningAiException("UPSTREAM_RATE_LIMIT", "AI 服务限流", false, null);
        }
        if (status >= 500) {
            // 5xx：供应商可能已经开始处理，结果不可确认
            throw new LearningAiException("UPSTREAM_ERROR", "AI 服务暂时不可用", true, null);
        }
        if (status >= 400) {
            throw new LearningAiException("UPSTREAM_REJECTED", "AI 服务拒绝了本次请求", false, null);
        }

        return parse(response.body());
    }

    private Completion parse(String raw) {
        try {
            JsonNode root = objectMapper.readTree(raw);
            JsonNode choices = root.get("choices");
            if (choices == null || !choices.isArray() || choices.isEmpty()) {
                throw new LearningAiException("BAD_RESPONSE", "AI 返回内容为空", false, null);
            }
            JsonNode message = choices.get(0).get("message");
            String text = message == null ? null : message.path("content").asText(null);
            if (text == null || text.isBlank()) {
                throw new LearningAiException("BAD_RESPONSE", "AI 返回内容为空", false, null);
            }
            Long promptTokens = null;
            Long completionTokens = null;
            JsonNode usage = root.get("usage");
            if (usage != null && !usage.isNull()) {
                if (usage.hasNonNull("prompt_tokens")) { promptTokens = usage.get("prompt_tokens").asLong(); }
                if (usage.hasNonNull("completion_tokens")) { completionTokens = usage.get("completion_tokens").asLong(); }
            }
            return new Completion(trim(text), promptTokens, completionTokens);
        } catch (LearningAiException e) {
            throw e;
        } catch (Exception e) {
            throw new LearningAiException("BAD_RESPONSE", "AI 返回格式异常", false, e);
        }
    }

    private String buildBody(Prompt prompt) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", prompt.model());
        payload.put("max_tokens", prompt.maxOutputTokens());
        payload.put("temperature", 0.3);
        payload.put("stream", false);

        List<Map<String, String>> messages = new ArrayList<>();
        messages.add(message("system", prompt.system()));
        messages.add(message("user", prompt.user()));
        payload.put("messages", messages);

        try {
            return objectMapper.writeValueAsString(payload);
        } catch (Exception e) {
            throw new LearningAiException("BUILD_FAILED", "请求构造失败", false, e);
        }
    }

    private static Map<String, String> message(String role, String content) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("role", role);
        m.put("content", content);
        return m;
    }

    private String trim(String text) {
        String value = text.trim();
        int max = properties.getMaxResponseChars();
        return value.length() > max ? value.substring(0, max) : value;
    }

    private static String trimTrailingSlash(String url) {
        return url != null && url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }
}
