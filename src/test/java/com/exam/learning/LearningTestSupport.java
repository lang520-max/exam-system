package com.exam.learning;

import com.exam.BaseIntegrationTest;
import com.exam.entity.Question;
import com.exam.entity.User;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 学习模块测试基座。
 *
 * <p>与 {@link BaseIntegrationTest} 一致：真实 Spring 容器 + H2 + 每个测试方法回滚。
 * 鉴权走真实的 {@code /api/auth/login} 换 JWT，而不是 {@code @WithMockUser} ——
 * 控制器用 {@code @AuthenticationPrincipal JwtUser} 取身份，
 * MockUser 的 principal 类型不同，注入进来会是 null，测出来的东西与线上不一致。</p>
 */
@AutoConfigureMockMvc
public abstract class LearningTestSupport extends BaseIntegrationTest {

    @Autowired
    protected MockMvc mockMvc;

    @Autowired
    protected ObjectMapper objectMapper;

    protected static final String PASSWORD = "123456";

    protected String token(User user) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"%s\",\"password\":\"%s\"}"
                                .formatted(user.getUsername(), PASSWORD)))
                .andExpect(status().isOk())
                .andReturn();
        return root(result).get("data").get("accessToken").asText();
    }

    /** 造一道带知识点的题（基类的 createQuestion 不带 category）。 */
    protected Question createCategorizedQuestion(Long bankId, int type, int difficulty,
                                                 String content, String answer, int score, String category) {
        Question question = createQuestion(bankId, type, difficulty, content, answer, score);
        question.setCategory(category);
        questionMapper.updateById(question);
        return questionMapper.selectById(question.getId());
    }

    /** 造一道填空题（主观题），可选带解析。 */
    protected Question createSubjectiveQuestion(Long bankId, String content, String answer, int score,
                                                String category, String analysis) {
        Question question = createCategorizedQuestion(bankId, 3, 2, content, answer, score, category);
        question.setAnalysis(analysis);
        questionMapper.updateById(question);
        return questionMapper.selectById(question.getId());
    }

    protected static String uuid() {
        return UUID.randomUUID().toString();
    }

    protected JsonNode root(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    protected JsonNode call(MockHttpServletRequestBuilder builder, String token, Object body) throws Exception {
        builder.header("Authorization", "Bearer " + token);
        if (body != null) {
            builder.contentType(MediaType.APPLICATION_JSON)
                    .content(body instanceof String s ? s : objectMapper.writeValueAsString(body));
        }
        MvcResult result = mockMvc.perform(builder).andReturn();
        return root(result);
    }

    protected JsonNode postJson(String url, String token, Object body) throws Exception {
        return call(post(url), token, body);
    }

    protected JsonNode putJson(String url, String token, Object body) throws Exception {
        return call(put(url), token, body);
    }

    protected JsonNode patchJson(String url, String token, Object body) throws Exception {
        return call(patch(url), token, body);
    }

    protected JsonNode getJson(String url, String token) throws Exception {
        return call(get(url), token, null);
    }

    protected JsonNode data(JsonNode root) {
        assertThat(root.get("code").asInt()).as("接口应返回 200，实际：" + root).isEqualTo(200);
        return root.get("data");
    }

    /** 创建一个题库练习会话，返回 data 节点。 */
    protected JsonNode createSession(String token, String mode, String strategy, Long bankId,
                                     Integer count, String penaltyRatio, Integer durationSeconds) throws Exception {
        String body = """
                {"requestId":"%s","mode":"%s","strategy":"%s",
                 "source":{"kind":"BANK","bankId":%d},
                 "count":%s,"penaltyRatio":%s,"durationSeconds":%s}
                """.formatted(uuid(), mode, strategy, bankId,
                count == null ? "null" : count,
                penaltyRatio == null ? "null" : "\"" + penaltyRatio + "\"",
                durationSeconds == null ? "null" : durationSeconds);
        return data(postJson("/api/learning/sessions", token, body));
    }
}
