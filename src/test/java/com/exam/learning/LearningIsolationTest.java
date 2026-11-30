package com.exam.learning;

import com.exam.common.constant.QuestionType;
import com.exam.entity.QuestionBank;
import com.exam.entity.User;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 归属校验：别人的会话、题目、自评一律 404。
 *
 * <p>用 404 而不是 403：403 等于确认「这条记录存在，只是不给你」，
 * 攻击者可以据此枚举出别人的会话 ID。</p>
 */
@DisplayName("个人刷题 · 资源归属隔离")
class LearningIsolationTest extends LearningTestSupport {

    @Test
    @DisplayName("看不到、改不了别人的会话与题目")
    void otherUsersResourcesAreInvisible() throws Exception {
        QuestionBank bank = createBank("隔离库_" + unique(), teacher.getId());
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "隔离题", "A", 5, "语法");

        String ownerToken = token(student);
        JsonNode session = createSession(ownerToken, "FREE", "RANDOM", bank.getId(), 1, null, null);
        long sid = session.get("id").asLong();
        long iid = session.get("items").get(0).get("id").asLong();

        User intruder = createUser("intruder_" + unique(), "另一位学生", 2);
        String intruderToken = token(intruder);

        assertThat(getJson("/api/learning/sessions/" + sid, intruderToken).get("code").asInt())
                .isEqualTo(404);
        assertThat(putJson("/api/learning/sessions/" + sid + "/items/" + iid + "/draft", intruderToken,
                "{\"answer\":\"A\",\"expectedVersion\":0}").get("code").asInt()).isEqualTo(404);
        assertThat(postJson("/api/learning/sessions/" + sid + "/items/" + iid + "/submit", intruderToken,
                "{\"requestId\":\"" + uuid() + "\",\"answer\":\"A\",\"expectedVersion\":0}")
                .get("code").asInt()).isEqualTo(404);
        assertThat(postJson("/api/learning/sessions/" + sid + "/finish", intruderToken, null)
                .get("code").asInt()).isEqualTo(404);
        assertThat(postJson("/api/learning/sessions/" + sid + "/abandon", intruderToken, null)
                .get("code").asInt()).isEqualTo(404);
        assertThat(putJson("/api/learning/sessions/" + sid + "/items/" + iid + "/self-grade", intruderToken,
                "{\"awardedScore\":\"1.00\",\"expectedVersion\":0}").get("code").asInt()).isEqualTo(404);

        // 历史里也看不到别人的会话
        JsonNode page = data(getJson("/api/learning/sessions?size=50", intruderToken));
        for (JsonNode record : page.get("records")) {
            assertThat(record.get("id").asLong()).isNotEqualTo(sid);
        }
    }

    @Test
    @DisplayName("把别人的题目 ID 放进自己的会话 URL 也失败")
    void itemMustBelongToTheSessionInUrl() throws Exception {
        QuestionBank bank = createBank("隔离库_" + unique(), teacher.getId());
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "题一", "A", 5, "语法");
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "题二", "A", 5, "语法");

        String token = token(student);
        JsonNode first = createSession(token, "FREE", "RANDOM", bank.getId(), 1, null, null);
        JsonNode second = createSession(token, "FREE", "RANDOM", bank.getId(), 1, null, null);
        long firstSid = first.get("id").asLong();
        long secondSid = second.get("id").asLong();
        long itemOfFirst = first.get("items").get(0).get("id").asLong();

        // 自己的会话，但题目来自另一个会话
        JsonNode response = putJson("/api/learning/sessions/" + secondSid + "/items/" + itemOfFirst + "/draft",
                token, "{\"answer\":\"A\",\"expectedVersion\":0}");
        assertThat(response.get("code").asInt()).isEqualTo(404);
    }

    @Test
    @DisplayName("教师也不能借学习接口查看别人的学习记录")
    void staffCannotReadStudentSessions() throws Exception {
        QuestionBank bank = createBank("隔离库_" + unique(), teacher.getId());
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "隔离题", "A", 5, "语法");
        JsonNode session = createSession(token(student), "FREE", "RANDOM", bank.getId(), 1, null, null);
        long sid = session.get("id").asLong();

        assertThat(getJson("/api/learning/sessions/" + sid, token(teacher)).get("code").asInt())
                .isEqualTo(404);
    }
}
