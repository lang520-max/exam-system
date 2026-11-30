package com.exam.learning;

import com.exam.common.constant.QuestionType;
import com.exam.entity.Question;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 自由练题主流程冒烟：创建 → 暂存 → 提交 → 看反馈。
 *
 * <p>先跑这一条，确认「控制器 → 应用服务 → mapper → H2」整条链路是通的，
 * 再往上加细粒度断言。这类冒烟测试放在单独一个类，出问题时的报错信息更容易读。</p>
 */
@DisplayName("个人刷题 · 自由练题冒烟")
class LearningSmokeTest extends LearningTestSupport {

    @Test
    @DisplayName("创建会话、暂存、提交后拿到正误与解析")
    void freePracticeRoundTrip() throws Exception {
        Question question = createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 2,
                "冒烟题干", "B", 3, "语法");
        question.setAnalysis("因为 B 才对");
        questionMapper.updateById(question);

        String token = token(student);
        JsonNode session = createSession(token, "FREE", "RANDOM", bank.getId(), 1, null, null);

        assertThat(session.get("status").asText()).isEqualTo("ACTIVE");
        assertThat(session.get("mode").asText()).isEqualTo("FREE");
        assertThat(session.get("penaltyRatio").asText()).isEqualTo("0.0000");
        assertThat(session.get("items")).hasSize(1);

        JsonNode item = session.get("items").get(0);
        long sessionId = session.get("id").asLong();
        long itemId = item.get("id").asLong();
        assertThat(item.get("content").asText()).isEqualTo("冒烟题干");
        assertThat(item.get("submitted").asBoolean()).isFalse();
        // 未提交前不给答案、解析、分数
        assertThat(item.get("correctAnswer").isNull()).isTrue();
        assertThat(item.get("analysis").isNull()).isTrue();
        assertThat(item.get("verdict").isNull()).isTrue();

        JsonNode draft = data(putJson("/api/learning/sessions/" + sessionId + "/items/" + itemId + "/draft",
                token, "{\"answer\":\"B\",\"expectedVersion\":0}"));
        assertThat(draft.get("version").asLong()).isEqualTo(1);

        JsonNode submitted = data(postJson(
                "/api/learning/sessions/" + sessionId + "/items/" + itemId + "/submit", token,
                "{\"requestId\":\"" + uuid() + "\",\"answer\":\"B\",\"confidence\":\"NORMAL\","
                        + "\"expectedVersion\":1}"));
        assertThat(submitted.get("submitted").asBoolean()).isTrue();
        assertThat(submitted.get("verdict").asText()).isEqualTo("CORRECT");
        assertThat(submitted.get("gradingSource").asText()).isEqualTo("AUTO");
        assertThat(submitted.get("signedScore").asText()).isEqualTo("3.00");
        assertThat(submitted.get("correctAnswer").asText()).isEqualTo("B");
        assertThat(submitted.get("analysis").asText()).isEqualTo("因为 B 才对");

        JsonNode detail = data(getJson("/api/learning/sessions/" + sessionId, token));
        assertThat(detail.get("knownScore").asText()).isEqualTo("3.00");
        assertThat(detail.get("pendingCount").asInt()).isZero();
        assertThat(detail.get("scoreFinalized").asBoolean()).isFalse();
    }
}
