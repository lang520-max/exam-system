package com.exam.learning;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 开关关闭时学习接口必须 404。
 *
 * <p>这条测试用<b>独立上下文</b>（{@code learning.enabled=false}）：开关是 Bean 注册条件，
 * 不能在一个已经启动的上下文里切换。它保护的是部署安全 ——
 * 后端与前端没联通时，生产上绝不能让人进到一个「答完看不到答案」的页面。</p>
 */
@SpringBootTest(properties = "learning.enabled=false")
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DisplayName("个人刷题 · 功能开关")
class LearningDisabledTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    @DisplayName("开关关闭时 /api/learning/** 返回 404，而不是空壳响应")
    void learningEndpointsAreAbsentWhenDisabled() throws Exception {
        String token = login();
        mockMvc.perform(get("/api/learning/config").header("Authorization", "Bearer " + token))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(404));
        mockMvc.perform(get("/api/learning/banks").header("Authorization", "Bearer " + token))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/learning/sessions")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"requestId\":\"x\",\"mode\":\"FREE\",\"strategy\":\"RANDOM\","
                                + "\"source\":{\"kind\":\"BANK\",\"bankId\":1},\"count\":1}"))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("开关关闭不影响旧自由练习接口")
    void legacyPracticeStillWorks() throws Exception {
        String token = login();
        mockMvc.perform(get("/api/practice/banks").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
    }

    private String login() throws Exception {
        var result = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"student01\",\"password\":\"123456\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString())
                .get("data").get("accessToken").asText();
    }
}
