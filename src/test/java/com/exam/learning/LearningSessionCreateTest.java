package com.exam.learning;

import com.exam.common.constant.QuestionType;
import com.exam.entity.Exam;
import com.exam.entity.Question;
import com.exam.mapper.ExamMapper;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 创建会话：幂等、范围校验、题量不足、答案不泄漏、完整卷。 */
@DisplayName("个人刷题 · 创建会话")
class LearningSessionCreateTest extends LearningTestSupport {

    @Autowired
    private ExamMapper examMapper;

    @Test
    @DisplayName("双击创建：同 requestId 同内容只产生一个会话")
    void createIsIdempotent() throws Exception {
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "幂等题1", "A", 5, "语法");
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "幂等题2", "A", 5, "语法");
        String token = token(student);
        String requestId = uuid();
        String body = """
                {"requestId":"%s","mode":"FREE","strategy":"RANDOM",
                 "source":{"kind":"BANK","bankId":%d},"count":2}
                """.formatted(requestId, bank.getId());

        JsonNode first = data(postJson("/api/learning/sessions", token, body));
        JsonNode second = data(postJson("/api/learning/sessions", token, body));
        assertThat(second.get("id").asLong()).isEqualTo(first.get("id").asLong());

        JsonNode page = data(getJson("/api/learning/sessions?size=50", token));
        long sameBank = 0;
        for (JsonNode record : page.get("records")) {
            if (record.get("bankId").asLong() == bank.getId()) {
                sameBank++;
            }
        }
        assertThat(sameBank).as("重复创建不应产生第二个会话").isEqualTo(1);
    }

    @Test
    @DisplayName("同 requestId 换内容：409 幂等冲突")
    void sameRequestIdDifferentPayloadConflicts() throws Exception {
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "幂等题", "A", 5, "语法");
        String token = token(student);
        String requestId = uuid();
        data(postJson("/api/learning/sessions", token, """
                {"requestId":"%s","mode":"FREE","strategy":"RANDOM",
                 "source":{"kind":"BANK","bankId":%d},"count":1}
                """.formatted(requestId, bank.getId())));

        JsonNode conflict = postJson("/api/learning/sessions", token, """
                {"requestId":"%s","mode":"FREE","strategy":"RANDOM",
                 "source":{"kind":"BANK","bankId":%d},"count":2}
                """.formatted(requestId, bank.getId()));
        assertThat(conflict.get("code").asInt()).isEqualTo(409);
        assertThat(conflict.get("message").asText()).startsWith("[IDEMPOTENCY_CONFLICT]");
    }

    @Test
    @DisplayName("自由练题不允许设置扣分比例")
    void freeModeRejectsPenalty() throws Exception {
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "题", "A", 5, "语法");
        JsonNode response = postJson("/api/learning/sessions", token(student), """
                {"requestId":"%s","mode":"FREE","strategy":"RANDOM",
                 "source":{"kind":"BANK","bankId":%d},"count":1,"penaltyRatio":"0.5000"}
                """.formatted(uuid(), bank.getId()));
        assertThat(response.get("code").asInt()).isEqualTo(400);
        assertThat(response.get("message").asText()).startsWith("[VALIDATION]");
    }

    @Test
    @DisplayName("模拟练习时长与题量越界都是 400，且不静默夹紧")
    void simulationBoundsAreEnforced() throws Exception {
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "题", "A", 5, "语法");
        String token = token(student);

        JsonNode shortDuration = postJson("/api/learning/sessions", token, """
                {"requestId":"%s","mode":"SIMULATION","strategy":"RANDOM",
                 "source":{"kind":"BANK","bankId":%d},"count":1,"durationSeconds":60}
                """.formatted(uuid(), bank.getId()));
        assertThat(shortDuration.get("code").asInt()).isEqualTo(400);

        JsonNode tooMany = postJson("/api/learning/sessions", token, """
                {"requestId":"%s","mode":"SIMULATION","strategy":"RANDOM",
                 "source":{"kind":"BANK","bankId":%d},"count":51}
                """.formatted(uuid(), bank.getId()));
        assertThat(tooMany.get("code").asInt()).isEqualTo(400);

        JsonNode badRatio = postJson("/api/learning/sessions", token, """
                {"requestId":"%s","mode":"SIMULATION","strategy":"RANDOM",
                 "source":{"kind":"BANK","bankId":%d},"count":1,"penaltyRatio":"0.33333"}
                """.formatted(uuid(), bank.getId()));
        assertThat(badRatio.get("code").asInt()).isEqualTo(400);
    }

    @Test
    @DisplayName("没有可练习题时 409 POOL_EMPTY，不创建空会话")
    void emptyPoolDoesNotCreateSession() throws Exception {
        var emptyBank = createBank("空题库_" + unique(), teacher.getId());
        String token = token(student);
        JsonNode response = postJson("/api/learning/sessions", token, """
                {"requestId":"%s","mode":"FREE","strategy":"RANDOM",
                 "source":{"kind":"BANK","bankId":%d},"count":5}
                """.formatted(uuid(), emptyBank.getId()));
        assertThat(response.get("code").asInt()).isEqualTo(409);
        assertThat(response.get("message").asText()).startsWith("[POOL_EMPTY]");

        JsonNode page = data(getJson("/api/learning/sessions?size=50", token));
        assertThat(page.get("total").asLong()).isZero();
    }

    @Test
    @DisplayName("题量不足时按实际数量建会话并标记 shortage")
    void shortageIsReported() throws Exception {
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "题1", "A", 5, "语法");
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "题2", "A", 5, "语法");
        JsonNode session = createSession(token(student), "FREE", "RANDOM", bank.getId(), 5, null, null);
        assertThat(session.get("requestedCount").asInt()).isEqualTo(5);
        assertThat(session.get("actualCount").asInt()).isEqualTo(2);
        assertThat(session.get("shortage").asBoolean()).isTrue();
        assertThat(session.get("fullScore").asText()).isEqualTo("10.00");
    }

    @Test
    @DisplayName("创建响应不下发答案、解析与原始快照")
    void createResponseDoesNotLeakAnswers() throws Exception {
        Question question = createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1,
                "不能泄题", "C", 5, "语法");
        question.setAnalysis("这段解析在提交前不能出现");
        questionMapper.updateById(question);

        String token = token(student);
        var result = mockMvc.perform(post("/api/learning/sessions")
                        .header("Authorization", "Bearer " + token)
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("""
                                {"requestId":"%s","mode":"FREE","strategy":"RANDOM",
                                 "source":{"kind":"BANK","bankId":%d},"count":1}
                                """.formatted(uuid(), bank.getId())))
                .andExpect(status().isOk())
                .andReturn();
        String raw = result.getResponse().getContentAsString(StandardCharsets.UTF_8);

        assertThat(raw).doesNotContain("snapshot");
        assertThat(raw).doesNotContain("这段解析在提交前不能出现");
        JsonNode item = root(result).get("data").get("items").get(0);
        assertThat(item.get("correctAnswer").isNull()).isTrue();
        assertThat(item.get("analysis").isNull()).isTrue();
        assertThat(item.get("verdict").isNull()).isTrue();
        assertThat(item.get("awardedScore").isNull()).isTrue();
        assertThat(item.get("content").asText()).isEqualTo("不能泄题");
        assertThat(item.get("options")).hasSize(4);
        assertThat(item.get("options").get(0).get("label").asText()).isEqualTo("A");
    }

    @Test
    @DisplayName("完整卷：按原卷顺序与卷面分建模拟会话，学生不能拿草稿卷")
    void paperSessionUsesPaperOrderAndScores() throws Exception {
        Question first = createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1,
                "卷题一", "A", 3, "语法");
        Question second = createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 2,
                "卷题二", "B", 4, "语法");
        Exam exam = new Exam();
        exam.setTitle("练习卷_" + unique());
        exam.setBankId(bank.getId());
        exam.setDuration(30);
        exam.setTotalScore(BigDecimal.valueOf(20));
        exam.setPassScore(BigDecimal.TEN);
        exam.setPaperType("模拟卷");
        // 故意让卷面分与题库分不同：判分必须用卷面分
        exam.setQuestionSnapshot("[{\"questionId\":" + second.getId() + ",\"score\":10},"
                + "{\"questionId\":" + first.getId() + ",\"score\":5}]");
        exam.setStatus(1);
        exam.setCreatedBy(teacher.getId());
        examMapper.insert(exam);

        String token = token(student);
        JsonNode session = data(postJson("/api/learning/sessions", token, """
                {"requestId":"%s","mode":"SIMULATION","strategy":"PAPER",
                 "source":{"kind":"PAPER","examId":%d},"penaltyRatio":"0.5000","durationSeconds":1800}
                """.formatted(uuid(), exam.getId())));

        assertThat(session.get("strategy").asText()).isEqualTo("PAPER");
        assertThat(session.get("actualCount").asInt()).isEqualTo(2);
        assertThat(session.get("shortage").asBoolean()).isFalse();
        assertThat(session.get("fullScore").asText()).isEqualTo("15.00");
        assertThat(session.get("deadlineAt").asText()).endsWith("+08:00");
        JsonNode items = session.get("items");
        assertThat(items.get(0).get("questionId").asLong()).isEqualTo(second.getId());
        assertThat(items.get(0).get("fullScore").asText()).isEqualTo("10.00");
        assertThat(items.get(1).get("fullScore").asText()).isEqualTo("5.00");

        // 草稿卷对学生等同于不存在
        exam.setStatus(0);
        examMapper.updateById(exam);
        JsonNode denied = postJson("/api/learning/sessions", token, """
                {"requestId":"%s","mode":"SIMULATION","strategy":"PAPER",
                 "source":{"kind":"PAPER","examId":%d}}
                """.formatted(uuid(), exam.getId()));
        assertThat(denied.get("code").asInt()).isEqualTo(404);
    }

    @Test
    @DisplayName("完整卷的任何一处不合格都 409，不静默缩卷、不去重、不跳过")
    void paperRejectsEveryInvalidComposition() throws Exception {
        Question q1 = createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "卷题一", "A", 3, "语法");
        Question q2 = createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "卷题二", "A", 3, "语法");
        var otherBank = createBank("别的库_" + unique(), teacher.getId());
        Question foreign = createCategorizedQuestion(otherBank.getId(), QuestionType.SINGLE, 1,
                "别库题", "A", 3, "语法");
        Question disabled = createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1,
                "停用题", "A", 3, "语法");
        disabled.setStatus(0);
        questionMapper.updateById(disabled);

        String token = token(student);
        assertPaperRejected(token, "[{\"questionId\":" + q1.getId() + ",\"score\":3},"
                + "{\"questionId\":" + q1.getId() + ",\"score\":3}]", "重复题目");
        assertPaperRejected(token, "[{\"questionId\":" + q1.getId() + ",\"score\":3},"
                + "{\"questionId\":" + foreign.getId() + ",\"score\":3}]", "非本库题");
        assertPaperRejected(token, "[{\"questionId\":" + disabled.getId() + ",\"score\":3}]", "停用题");
        assertPaperRejected(token, "[{\"questionId\":" + q2.getId() + ",\"score\":0}]", "零分题");
        assertPaperRejected(token, "[{\"questionId\":" + q2.getId() + ",\"score\":3.333}]", "分值精度");
        assertPaperRejected(token, "[{\"questionId\":0,\"score\":3}]", "非法 ID");
        assertPaperRejected(token, "[{\"questionId\":" + q2.getId() + "}]", "缺分值");
    }

    private void assertPaperRejected(String token, String snapshot, String reason) throws Exception {
        Exam exam = new Exam();
        exam.setTitle("坏卷_" + unique());
        exam.setBankId(bank.getId());
        exam.setDuration(30);
        exam.setTotalScore(BigDecimal.TEN);
        exam.setPassScore(BigDecimal.valueOf(5));
        exam.setPaperType("模拟卷");
        exam.setQuestionSnapshot(snapshot);
        exam.setStatus(1);
        exam.setCreatedBy(teacher.getId());
        examMapper.insert(exam);
        JsonNode response = postJson("/api/learning/sessions", token, """
                {"requestId":"%s","mode":"SIMULATION","strategy":"PAPER",
                 "source":{"kind":"PAPER","examId":%d}}
                """.formatted(uuid(), exam.getId()));
        assertThat(response.get("code").asInt()).as("应当拒绝：" + reason).isEqualTo(409);
        assertThat(response.get("message").asText()).startsWith("[PAPER_INVALID]");
    }
}
