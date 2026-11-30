package com.exam.learning;

import com.exam.common.constant.QuestionType;
import com.exam.entity.QuestionBank;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** 自由练题：判分、幂等重试、版本冲突、主观题自评、信心标记。 */
@DisplayName("个人刷题 · 自由练题作答")
class LearningFreePracticeTest extends LearningTestSupport {

    @Test
    @DisplayName("答错得 0 分（自由练题不扣分）")
    void wrongAnswerScoresZero() throws Exception {
        QuestionBank bank = createBank("练习库_" + unique(), teacher.getId());
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "选择题", "B", 5, "语法");
        String token = token(student);
        JsonNode session = createSession(token, "FREE", "RANDOM", bank.getId(), 1, null, null);
        long sid = session.get("id").asLong();
        long iid = session.get("items").get(0).get("id").asLong();

        JsonNode item = data(submit(token, sid, iid, uuid(), "A", "NORMAL", 0));
        assertThat(item.get("verdict").asText()).isEqualTo("WRONG");
        assertThat(item.get("awardedScore").asText()).isEqualTo("0.00");
        assertThat(item.get("signedScore").asText()).isEqualTo("0.00");
        assertThat(item.get("correctAnswer").asText()).isEqualTo("B");
    }

    @Test
    @DisplayName("空白提交记为未作答，不是 0 分结论之外的猜测")
    void blankSubmitIsUnanswered() throws Exception {
        QuestionBank bank = createBank("练习库_" + unique(), teacher.getId());
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "选择题", "B", 5, "语法");
        String token = token(student);
        JsonNode session = createSession(token, "FREE", "RANDOM", bank.getId(), 1, null, null);
        long sid = session.get("id").asLong();
        long iid = session.get("items").get(0).get("id").asLong();

        JsonNode item = data(submit(token, sid, iid, uuid(), "", "NORMAL", 0));
        assertThat(item.get("verdict").asText()).isEqualTo("UNANSWERED");
        assertThat(item.get("signedScore").asText()).isEqualTo("0.00");
    }

    @Test
    @DisplayName("同 requestId 重试返回原结果，不重复计分")
    void retryWithSameRequestIdReturnsOriginalResult() throws Exception {
        QuestionBank bank = createBank("练习库_" + unique(), teacher.getId());
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "选择题", "B", 5, "语法");
        String token = token(student);
        JsonNode session = createSession(token, "FREE", "RANDOM", bank.getId(), 1, null, null);
        long sid = session.get("id").asLong();
        long iid = session.get("items").get(0).get("id").asLong();
        String requestId = uuid();

        JsonNode first = data(submit(token, sid, iid, requestId, "B", "NORMAL", 0));
        // 网络重试：同一个 requestId、同样的内容，但前端可能带着已经过期的 version
        JsonNode retried = data(submit(token, sid, iid, requestId, "B", "NORMAL", 0));
        assertThat(retried.get("version").asLong()).isEqualTo(first.get("version").asLong());

        JsonNode detail = data(getJson("/api/learning/sessions/" + sid, token));
        assertThat(detail.get("knownScore").asText()).as("不能重复计分").isEqualTo("5.00");
    }

    @Test
    @DisplayName("同 requestId 换答案：409 幂等冲突；换新 ID 改答案：409 已提交")
    void conflictingSubmissionsAreRejected() throws Exception {
        QuestionBank bank = createBank("练习库_" + unique(), teacher.getId());
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "选择题", "B", 5, "语法");
        String token = token(student);
        JsonNode session = createSession(token, "FREE", "RANDOM", bank.getId(), 1, null, null);
        long sid = session.get("id").asLong();
        long iid = session.get("items").get(0).get("id").asLong();
        String requestId = uuid();
        data(submit(token, sid, iid, requestId, "B", "NORMAL", 0));

        JsonNode changedPayload = submit(token, sid, iid, requestId, "A", "NORMAL", 0);
        assertThat(changedPayload.get("code").asInt()).isEqualTo(409);
        assertThat(changedPayload.get("message").asText()).startsWith("[IDEMPOTENCY_CONFLICT]");

        JsonNode newId = submit(token, sid, iid, uuid(), "A", "NORMAL", 1);
        assertThat(newId.get("code").asInt()).isEqualTo(409);
        assertThat(newId.get("message").asText()).startsWith("[ALREADY_SUBMITTED]");
    }

    @Test
    @DisplayName("旧版本号提交：409 版本冲突")
    void staleVersionConflicts() throws Exception {
        QuestionBank bank = createBank("练习库_" + unique(), teacher.getId());
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "选择题", "B", 5, "语法");
        String token = token(student);
        JsonNode session = createSession(token, "FREE", "RANDOM", bank.getId(), 1, null, null);
        long sid = session.get("id").asLong();
        long iid = session.get("items").get(0).get("id").asLong();

        data(putJson("/api/learning/sessions/" + sid + "/items/" + iid + "/draft", token,
                "{\"answer\":\"B\",\"expectedVersion\":0}"));
        // 第二个标签页还拿着 version=0
        JsonNode conflict = submit(token, sid, iid, uuid(), "B", "NORMAL", 0);
        assertThat(conflict.get("code").asInt()).isEqualTo(409);
        assertThat(conflict.get("message").asText()).startsWith("[VERSION_CONFLICT]");
    }

    @Test
    @DisplayName("主观题：非空作答为待评价，自评后重算而不是累加")
    void subjectiveSelfGradeRecalculates() throws Exception {
        QuestionBank bank = createBank("练习库_" + unique(), teacher.getId());
        createSubjectiveQuestion(bank.getId(), "请说明积分中值定理", "参考答案", 10, "积分", "解析正文");
        String token = token(student);
        JsonNode session = createSession(token, "FREE", "RANDOM", bank.getId(), 1, null, null);
        long sid = session.get("id").asLong();
        long iid = session.get("items").get(0).get("id").asLong();

        JsonNode item = data(submit(token, sid, iid, uuid(), "我的作答", "NORMAL", 0));
        assertThat(item.get("verdict").asText()).isEqualTo("PENDING");
        assertThat(item.get("awardedScore").isNull()).as("未评价不能假装 0 分").isTrue();
        assertThat(item.get("signedScore").isNull()).isTrue();
        assertThat(item.get("gradingSource").isNull()).isTrue();

        JsonNode detail = data(getJson("/api/learning/sessions/" + sid, token));
        assertThat(detail.get("pendingCount").asInt()).isEqualTo(1);
        assertThat(detail.get("knownScore").asText()).isEqualTo("0.00");
        assertThat(detail.get("scoreFinalized").asBoolean()).isFalse();

        JsonNode graded = data(putJson("/api/learning/sessions/" + sid + "/items/" + iid + "/self-grade",
                token, "{\"awardedScore\":\"6.50\",\"expectedVersion\":" + item.get("version").asLong() + "}"));
        assertThat(graded.get("item").get("verdict").asText()).isEqualTo("PARTIAL");
        assertThat(graded.get("item").get("gradingSource").asText()).isEqualTo("SELF");
        assertThat(graded.get("item").get("awardedScore").asText()).isEqualTo("6.50");
        assertThat(graded.get("session").get("knownScore").asText()).isEqualTo("6.50");
        assertThat(graded.get("session").get("pendingCount").asInt()).isZero();

        long version = graded.get("item").get("version").asLong();
        JsonNode regraded = data(putJson("/api/learning/sessions/" + sid + "/items/" + iid + "/self-grade",
                token, "{\"awardedScore\":\"8.00\",\"expectedVersion\":" + version + "}"));
        assertThat(regraded.get("item").get("verdict").asText()).isEqualTo("PARTIAL");
        assertThat(regraded.get("session").get("knownScore").asText())
                .as("重复自评要重算，不能把 6.50 再加 8.00").isEqualTo("8.00");

        long version2 = regraded.get("item").get("version").asLong();
        JsonNode full = data(putJson("/api/learning/sessions/" + sid + "/items/" + iid + "/self-grade",
                token, "{\"awardedScore\":\"10.00\",\"expectedVersion\":" + version2 + "}"));
        assertThat(full.get("item").get("verdict").asText()).isEqualTo("CORRECT");
        assertThat(full.get("session").get("knownScore").asText()).isEqualTo("10.00");
    }

    @Test
    @DisplayName("自评 0 分按答错处理，且越界分数被拒绝")
    void selfGradeZeroAndBounds() throws Exception {
        QuestionBank bank = createBank("练习库_" + unique(), teacher.getId());
        createSubjectiveQuestion(bank.getId(), "简述牛顿-莱布尼茨公式", "答案", 10, "积分", null);
        String token = token(student);
        JsonNode session = createSession(token, "FREE", "RANDOM", bank.getId(), 1, null, null);
        long sid = session.get("id").asLong();
        long iid = session.get("items").get(0).get("id").asLong();
        JsonNode item = data(submit(token, sid, iid, uuid(), "乱写", "NORMAL", 0));
        long version = item.get("version").asLong();

        JsonNode tooBig = putJson("/api/learning/sessions/" + sid + "/items/" + iid + "/self-grade",
                token, "{\"awardedScore\":\"11.00\",\"expectedVersion\":" + version + "}");
        assertThat(tooBig.get("code").asInt()).isEqualTo(400);

        JsonNode zero = data(putJson("/api/learning/sessions/" + sid + "/items/" + iid + "/self-grade",
                token, "{\"awardedScore\":\"0.00\",\"expectedVersion\":" + version + "}"));
        assertThat(zero.get("item").get("verdict").asText()).isEqualTo("WRONG");
        assertThat(zero.get("item").get("signedScore").asText()).isEqualTo("0.00");
        assertThat(zero.get("session").get("knownScore").asText()).isEqualTo("0.00");
    }

    @Test
    @DisplayName("客观题不能自评；未提交的主观题不能自评")
    void selfGradeGuards() throws Exception {
        QuestionBank bank = createBank("练习库_" + unique(), teacher.getId());
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "选择题", "B", 5, "语法");
        String token = token(student);
        JsonNode session = createSession(token, "FREE", "RANDOM", bank.getId(), 1, null, null);
        long sid = session.get("id").asLong();
        long iid = session.get("items").get(0).get("id").asLong();

        JsonNode notSubmitted = putJson("/api/learning/sessions/" + sid + "/items/" + iid + "/self-grade",
                token, "{\"awardedScore\":\"1.00\",\"expectedVersion\":0}");
        assertThat(notSubmitted.get("code").asInt()).isEqualTo(409);

        data(submit(token, sid, iid, uuid(), "B", "NORMAL", 0));
        JsonNode objective = putJson("/api/learning/sessions/" + sid + "/items/" + iid + "/self-grade",
                token, "{\"awardedScore\":\"1.00\",\"expectedVersion\":2}");
        assertThat(objective.get("code").asInt()).isEqualTo(400);
    }

    @Test
    @DisplayName("信心标记：提交后才能标记，非法值被拒绝")
    void confidenceMarking() throws Exception {
        QuestionBank bank = createBank("练习库_" + unique(), teacher.getId());
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "选择题", "B", 5, "语法");
        String token = token(student);
        JsonNode session = createSession(token, "FREE", "RANDOM", bank.getId(), 1, null, null);
        long sid = session.get("id").asLong();
        long iid = session.get("items").get(0).get("id").asLong();

        JsonNode early = patchJson("/api/learning/sessions/" + sid + "/items/" + iid + "/confidence",
                token, "{\"confidence\":\"GUESSED\",\"expectedVersion\":0}");
        assertThat(early.get("code").asInt()).isEqualTo(409);

        JsonNode submitted = data(submit(token, sid, iid, uuid(), "B", "NORMAL", 0));
        long version = submitted.get("version").asLong();
        JsonNode marked = data(patchJson("/api/learning/sessions/" + sid + "/items/" + iid + "/confidence",
                token, "{\"confidence\":\"GUESSED\",\"expectedVersion\":" + version + "}"));
        assertThat(marked.get("confidence").asText()).isEqualTo("GUESSED");
        assertThat(marked.get("version").asLong()).isEqualTo(version + 1);

        JsonNode invalid = patchJson("/api/learning/sessions/" + sid + "/items/" + iid + "/confidence",
                token, "{\"confidence\":\"SURE\",\"expectedVersion\":" + (version + 1) + "}");
        assertThat(invalid.get("code").asInt()).isEqualTo(400);
    }

    @Test
    @DisplayName("超长作答返回 413，不静默截断")
    void oversizedAnswerIsRejected() throws Exception {
        QuestionBank bank = createBank("练习库_" + unique(), teacher.getId());
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "选择题", "B", 5, "语法");
        String token = token(student);
        JsonNode session = createSession(token, "FREE", "RANDOM", bank.getId(), 1, null, null);
        long sid = session.get("id").asLong();
        long iid = session.get("items").get(0).get("id").asLong();

        JsonNode response = submit(token, sid, iid, uuid(), "A".repeat(10001), "NORMAL", 0);
        assertThat(response.get("code").asInt()).isEqualTo(413);
        assertThat(response.get("message").asText()).startsWith("[PAYLOAD_TOO_LARGE]");
    }

    @Test
    @DisplayName("模拟练习不能逐题提交")
    void simulationRejectsItemSubmit() throws Exception {
        QuestionBank bank = createBank("练习库_" + unique(), teacher.getId());
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "选择题", "B", 5, "语法");
        String token = token(student);
        JsonNode session = createSession(token, "SIMULATION", "RANDOM", bank.getId(), 1, "0.5000", 1800);
        long sid = session.get("id").asLong();
        long iid = session.get("items").get(0).get("id").asLong();

        JsonNode response = submit(token, sid, iid, uuid(), "B", "NORMAL", 0);
        assertThat(response.get("code").asInt()).isEqualTo(409);
        assertThat(response.get("message").asText()).startsWith("[MODE_NOT_ALLOWED]");
    }

    private JsonNode submit(String token, long sid, long iid, String requestId,
                            String answer, String confidence, long expectedVersion) throws Exception {
        return postJson("/api/learning/sessions/" + sid + "/items/" + iid + "/submit", token,
                objectMapper.writeValueAsString(java.util.Map.of(
                        "requestId", requestId,
                        "answer", answer,
                        "confidence", confidence,
                        "expectedVersion", expectedVersion)));
    }
}
