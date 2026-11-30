package com.exam.learning;

import com.exam.common.constant.QuestionType;
import com.exam.entity.Question;
import com.exam.entity.QuestionBank;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** 历史分页、草稿恢复、自由练题结束后的最终态。 */
@DisplayName("个人刷题 · 历史与恢复")
class LearningHistoryTest extends LearningTestSupport {

    @Test
    @DisplayName("历史列表：按状态过滤、不含快照与答案")
    void historyIsFilterableAndDoesNotLeakSnapshots() throws Exception {
        QuestionBank bank = createBank("历史库_" + unique(), teacher.getId());
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "题一", "A", 5, "语法");
        String token = token(student);

        JsonNode finished = createSession(token, "FREE", "RANDOM", bank.getId(), 1, null, null);
        data(postJson("/api/learning/sessions/" + finished.get("id").asLong() + "/finish", token, null));
        JsonNode active = createSession(token, "FREE", "RANDOM", bank.getId(), 1, null, null);

        JsonNode activePage = data(getJson(
                "/api/learning/sessions?status=ACTIVE&bankId=" + bank.getId() + "&size=20", token));
        assertThat(activePage.get("total").asLong()).isEqualTo(1);
        assertThat(activePage.get("records").get(0).get("id").asLong())
                .isEqualTo(active.get("id").asLong());

        JsonNode finishedPage = data(getJson(
                "/api/learning/sessions?status=FINISHED&bankId=" + bank.getId(), token));
        assertThat(finishedPage.get("total").asLong()).isEqualTo(1);
        JsonNode record = finishedPage.get("records").get(0);
        assertThat(record.has("items")).as("摘要不带题目").isFalse();
        assertThat(record.toString()).doesNotContain("snapshot").doesNotContain("analysis");
        assertThat(record.get("fullScore").asText()).isEqualTo("5.00");
    }

    @Test
    @DisplayName("非法的状态过滤与超大分页参数被拒绝/夹紧")
    void invalidPagingInputIsRejected() throws Exception {
        String token = token(student);
        JsonNode badStatus = getJson("/api/learning/sessions?status=DONE", token);
        assertThat(badStatus.get("code").asInt()).isEqualTo(400);

        JsonNode page = data(getJson("/api/learning/sessions?size=999", token));
        assertThat(page.get("size").asInt()).as("size 上限 50").isEqualTo(50);
    }

    @Test
    @DisplayName("断线重进：详情里能看到已保存的草稿，并且能继续提交")
    void draftSurvivesReconnect() throws Exception {
        QuestionBank bank = createBank("恢复库_" + unique(), teacher.getId());
        Question question = createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1,
                "恢复题", "A", 5, "语法");
        String token = token(student);
        JsonNode session = createSession(token, "FREE", "RANDOM", bank.getId(), 1, null, null);
        long sid = session.get("id").asLong();
        long iid = session.get("items").get(0).get("id").asLong();
        data(putJson("/api/learning/sessions/" + sid + "/items/" + iid + "/draft", token,
                "{\"answer\":\"B\",\"expectedVersion\":0}"));

        // 模拟「关掉页面再打开」：只带 sessionId 重新拉详情
        JsonNode reopened = data(getJson("/api/learning/sessions/" + sid, token));
        JsonNode item = reopened.get("items").get(0);
        assertThat(item.get("draftAnswer").asText()).isEqualTo("B");
        assertThat(item.get("submitted").asBoolean()).isFalse();
        assertThat(item.get("questionId").asLong()).isEqualTo(question.getId());

        // 继续作答：用详情里的 version 提交
        JsonNode submitted = data(postJson("/api/learning/sessions/" + sid + "/items/" + iid + "/submit",
                token, "{\"requestId\":\"" + uuid() + "\",\"answer\":\"A\","
                        + "\"expectedVersion\":" + item.get("version").asLong() + "}"));
        assertThat(submitted.get("verdict").asText()).isEqualTo("CORRECT");
    }

    @Test
    @DisplayName("自由练题结束：未提交题记 0 分但不产生证据，最终态可确定")
    void freeSessionFinishFinalizesTotals() throws Exception {
        QuestionBank bank = createBank("历史库_" + unique(), teacher.getId());
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "做对", "A", 5, "语法");
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "没做", "A", 5, "语法");
        String token = token(student);
        JsonNode session = createSession(token, "FREE", "RANDOM", bank.getId(), 2, null, null);
        long sid = session.get("id").asLong();
        long firstItem = session.get("items").get(0).get("id").asLong();
        data(postJson("/api/learning/sessions/" + sid + "/items/" + firstItem + "/submit", token,
                "{\"requestId\":\"" + uuid() + "\",\"answer\":\"A\",\"expectedVersion\":0}"));

        JsonNode finished = data(postJson("/api/learning/sessions/" + sid + "/finish", token, null));
        assertThat(finished.get("status").asText()).isEqualTo("FINISHED");
        assertThat(finished.get("knownScore").asText()).isEqualTo("5.00");
        assertThat(finished.get("pendingCount").asInt()).isZero();
        assertThat(finished.get("scoreFinalized").asBoolean()).isTrue();

        JsonNode knowledge = data(getJson("/api/learning/knowledge?bankId=" + bank.getId(), token));
        assertThat(knowledge.get("categories").get(0).get("objective").get("sampleCount").asInt())
                .as("没提交的题不算证据").isEqualTo(1);
    }

    @Test
    @DisplayName("不存在的题库返回 404")
    void unknownBankIsNotFound() throws Exception {
        JsonNode response = getJson("/api/learning/knowledge?bankId=999999", token(student));
        assertThat(response.get("code").asInt()).isEqualTo(404);
    }
}
