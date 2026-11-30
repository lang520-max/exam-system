package com.exam.learning;

import com.exam.common.constant.QuestionType;
import com.exam.entity.Question;
import com.exam.entity.QuestionBank;
import com.exam.learning.persistence.LearningSessionItemMapper;
import com.exam.learning.persistence.LearningSessionMapper;
import com.exam.learning.persistence.entity.LearningSession;
import com.exam.learning.persistence.entity.LearningSessionItem;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** 模拟练习：只暂存、整卷判分、负总分、待评价、到期结束、放弃。 */
@DisplayName("个人刷题 · 模拟练习")
class LearningSimulationTest extends LearningTestSupport {

    @Autowired
    private LearningSessionMapper sessionMapper;
    @Autowired
    private LearningSessionItemMapper itemMapper;

    @Test
    @DisplayName("3 分题 + 50% 扣分：答对 +3.00、答错 -1.50、空题 0.00")
    void simulationScoresWithPenalty() throws Exception {
        QuestionBank bank = createBank("模拟库_" + unique(), teacher.getId());
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "题一", "A", 3, "语法");
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "题二", "A", 3, "语法");
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "题三", "A", 3, "语法");
        String token = token(student);
        JsonNode session = createSession(token, "SIMULATION", "RANDOM", bank.getId(), 3, "0.5000", 1800);
        long sid = session.get("id").asLong();
        JsonNode items = session.get("items");
        assertThat(items).hasSize(3);

        // 进行中：不给汇总分，也不给任何一题的正误
        assertThat(session.get("knownScore").isNull()).isTrue();
        assertThat(session.get("pendingCount").isNull()).isTrue();
        assertThat(session.get("scoreFinalized").isNull()).isTrue();
        for (JsonNode item : items) {
            assertThat(item.get("verdict").isNull()).isTrue();
            assertThat(item.get("correctAnswer").isNull()).isTrue();
        }

        long first = items.get(0).get("id").asLong();
        long second = items.get(1).get("id").asLong();
        long third = items.get(2).get("id").asLong();
        data(putJson("/api/learning/sessions/" + sid + "/items/" + first + "/draft", token,
                "{\"answer\":\"A\",\"expectedVersion\":0}"));
        data(putJson("/api/learning/sessions/" + sid + "/items/" + second + "/draft", token,
                "{\"answer\":\"B\",\"expectedVersion\":0}"));
        // 第三题不暂存 = 空题

        JsonNode finished = data(postJson("/api/learning/sessions/" + sid + "/finish", token, null));
        assertThat(finished.get("status").asText()).isEqualTo("FINISHED");
        assertThat(finished.get("knownScore").asText()).isEqualTo("1.50");
        assertThat(finished.get("pendingCount").asInt()).isZero();
        assertThat(finished.get("scoreFinalized").asBoolean()).isTrue();

        JsonNode graded = finished.get("items");
        assertThat(graded.get(0).get("verdict").asText()).isEqualTo("CORRECT");
        assertThat(graded.get(0).get("signedScore").asText()).isEqualTo("3.00");
        assertThat(graded.get(1).get("verdict").asText()).isEqualTo("WRONG");
        assertThat(graded.get(1).get("signedScore").asText()).isEqualTo("-1.50");
        assertThat(graded.get(2).get("verdict").asText()).isEqualTo("UNANSWERED");
        assertThat(graded.get(2).get("signedScore").asText()).isEqualTo("0.00");
        // 交卷后可以看到参考答案
        assertThat(graded.get(0).get("correctAnswer").asText()).isEqualTo("A");
    }

    @Test
    @DisplayName("全错可以负总分，不做零分夹紧")
    void allWrongYieldsNegativeTotal() throws Exception {
        QuestionBank bank = createBank("模拟库_" + unique(), teacher.getId());
        for (int i = 0; i < 3; i++) {
            createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "题" + i, "A", 3, "语法");
        }
        String token = token(student);
        JsonNode session = createSession(token, "SIMULATION", "RANDOM", bank.getId(), 3, "0.5000", 1800);
        long sid = session.get("id").asLong();
        for (JsonNode item : session.get("items")) {
            data(putJson("/api/learning/sessions/" + sid + "/items/" + item.get("id").asLong() + "/draft",
                    token, "{\"answer\":\"D\",\"expectedVersion\":0}"));
        }
        JsonNode finished = data(postJson("/api/learning/sessions/" + sid + "/finish", token, null));
        assertThat(finished.get("knownScore").asText()).isEqualTo("-4.50");
    }

    @Test
    @DisplayName("0.3333 比例：每题先舍入到两位小数再累加")
    void roundingFollowsPolicy() throws Exception {
        QuestionBank bank = createBank("模拟库_" + unique(), teacher.getId());
        for (int i = 0; i < 3; i++) {
            createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "题" + i, "A", 3, "语法");
        }
        String token = token(student);
        JsonNode session = createSession(token, "SIMULATION", "RANDOM", bank.getId(), 3, "0.3333", 1800);
        long sid = session.get("id").asLong();
        for (JsonNode item : session.get("items")) {
            data(putJson("/api/learning/sessions/" + sid + "/items/" + item.get("id").asLong() + "/draft",
                    token, "{\"answer\":\"D\",\"expectedVersion\":0}"));
        }
        JsonNode finished = data(postJson("/api/learning/sessions/" + sid + "/finish", token, null));
        // 3 × 0.3333 = 0.9999 → 每题 -1.00，三题 -3.00
        assertThat(finished.get("knownScore").asText()).isEqualTo("-3.00");
    }

    @Test
    @DisplayName("模拟练习的主观题待评价：分数不给结论，pendingCount 不为 0")
    void subjectivePendingBlocksFinalized() throws Exception {
        QuestionBank bank = createBank("模拟库_" + unique(), teacher.getId());
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "客观题", "A", 3, "语法");
        createSubjectiveQuestion(bank.getId(), "简答题", "参考答案", 5, "语法", "解析");
        String token = token(student);
        JsonNode session = createSession(token, "SIMULATION", "RANDOM", bank.getId(), 2, "0.5000", 1800);
        long sid = session.get("id").asLong();

        for (JsonNode item : session.get("items")) {
            String answer = item.get("type").asInt() >= 3 ? "我的简答" : "A";
            data(putJson("/api/learning/sessions/" + sid + "/items/" + item.get("id").asLong() + "/draft",
                    token, objectMapper.writeValueAsString(java.util.Map.of("answer", answer,
                            "expectedVersion", 0))));
        }

        JsonNode finished = data(postJson("/api/learning/sessions/" + sid + "/finish", token, null));
        assertThat(finished.get("pendingCount").asInt()).isEqualTo(1);
        assertThat(finished.get("scoreFinalized").asBoolean())
                .as("有未评价题时不能称为最终成绩").isFalse();
        // 已确定得分只有客观题的 3.00
        assertThat(finished.get("knownScore").asText()).isEqualTo("3.00");

        JsonNode subjective = null;
        for (JsonNode item : finished.get("items")) {
            if (item.get("type").asInt() >= 3) {
                subjective = item;
            }
        }
        assertThat(subjective).isNotNull();
        assertThat(subjective.get("verdict").asText()).isEqualTo("PENDING");
        assertThat(subjective.get("awardedScore").isNull()).isTrue();

        JsonNode graded = data(putJson("/api/learning/sessions/" + sid + "/items/"
                + subjective.get("id").asLong() + "/self-grade", token,
                "{\"awardedScore\":\"5.00\",\"expectedVersion\":" + subjective.get("version").asLong() + "}"));
        assertThat(graded.get("session").get("pendingCount").asInt()).isZero();
        assertThat(graded.get("session").get("scoreFinalized").asBoolean()).isTrue();
        assertThat(graded.get("session").get("knownScore").asText()).isEqualTo("8.00");
    }

    @Test
    @DisplayName("重复交卷返回同一结果，不重复计分")
    void finishIsIdempotent() throws Exception {
        QuestionBank bank = createBank("模拟库_" + unique(), teacher.getId());
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "题一", "A", 3, "语法");
        String token = token(student);
        JsonNode session = createSession(token, "SIMULATION", "RANDOM", bank.getId(), 1, "0.5000", 1800);
        long sid = session.get("id").asLong();
        long iid = session.get("items").get(0).get("id").asLong();
        data(putJson("/api/learning/sessions/" + sid + "/items/" + iid + "/draft", token,
                "{\"answer\":\"A\",\"expectedVersion\":0}"));

        JsonNode first = data(postJson("/api/learning/sessions/" + sid + "/finish", token, null));
        JsonNode second = data(postJson("/api/learning/sessions/" + sid + "/finish", token, null));
        assertThat(second.get("knownScore").asText()).isEqualTo(first.get("knownScore").asText());
        assertThat(second.get("knownScore").asText()).isEqualTo("3.00");
        assertThat(second.get("status").asText()).isEqualTo("FINISHED");
    }

    @Test
    @DisplayName("结束后不能再改草稿，也不能再提交")
    void finishedSessionRejectsWrites() throws Exception {
        QuestionBank bank = createBank("模拟库_" + unique(), teacher.getId());
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "题一", "A", 3, "语法");
        String token = token(student);
        JsonNode session = createSession(token, "SIMULATION", "RANDOM", bank.getId(), 1, "0.5000", 1800);
        long sid = session.get("id").asLong();
        long iid = session.get("items").get(0).get("id").asLong();
        data(postJson("/api/learning/sessions/" + sid + "/finish", token, null));

        JsonNode draft = putJson("/api/learning/sessions/" + sid + "/items/" + iid + "/draft", token,
                "{\"answer\":\"A\",\"expectedVersion\":0}");
        assertThat(draft.get("code").asInt()).isEqualTo(409);
        assertThat(draft.get("message").asText()).startsWith("[SESSION_NOT_ACTIVE]");
    }

    @Test
    @DisplayName("到期的会话：读取时自动结束，之后不能继续写")
    void expiredSessionIsClosedOnRead() throws Exception {
        QuestionBank bank = createBank("模拟库_" + unique(), teacher.getId());
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "题一", "A", 3, "语法");
        String token = token(student);
        JsonNode session = createSession(token, "SIMULATION", "RANDOM", bank.getId(), 1, "0.5000", 300);
        long sid = session.get("id").asLong();
        long iid = session.get("items").get(0).get("id").asLong();
        data(putJson("/api/learning/sessions/" + sid + "/items/" + iid + "/draft", token,
                "{\"answer\":\"A\",\"expectedVersion\":0}"));

        forceDeadlineIntoPast(sid);

        JsonNode detail = data(getJson("/api/learning/sessions/" + sid, token));
        assertThat(detail.get("status").asText()).as("读取时应把到期会话结束掉").isEqualTo("FINISHED");
        assertThat(detail.get("knownScore").asText()).isEqualTo("3.00");

        JsonNode write = putJson("/api/learning/sessions/" + sid + "/items/" + iid + "/draft", token,
                "{\"answer\":\"B\",\"expectedVersion\":1}");
        assertThat(write.get("code").asInt()).isEqualTo(409);
    }

    @Test
    @DisplayName("放弃：状态变 ABANDONED，草稿不再判分，且不产生表现证据")
    void abandonKeepsNoEvidence() throws Exception {
        QuestionBank bank = createBank("模拟库_" + unique(), teacher.getId());
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "题一", "A", 3, "语法");
        String token = token(student);
        JsonNode session = createSession(token, "SIMULATION", "RANDOM", bank.getId(), 1, "0.5000", 1800);
        long sid = session.get("id").asLong();
        long iid = session.get("items").get(0).get("id").asLong();
        data(putJson("/api/learning/sessions/" + sid + "/items/" + iid + "/draft", token,
                "{\"answer\":\"A\",\"expectedVersion\":0}"));

        JsonNode abandoned = data(postJson("/api/learning/sessions/" + sid + "/abandon", token, null));
        assertThat(abandoned.get("status").asText()).isEqualTo("ABANDONED");
        JsonNode item = abandoned.get("items").get(0);
        assertThat(item.get("submitted").asBoolean()).isFalse();
        assertThat(item.get("correctAnswer").isNull()).as("放弃的未提交题仍隐藏答案").isTrue();

        // 再次放弃：幂等
        JsonNode again = data(postJson("/api/learning/sessions/" + sid + "/abandon", token, null));
        assertThat(again.get("status").asText()).isEqualTo("ABANDONED");

        JsonNode knowledge = data(getJson("/api/learning/knowledge?bankId=" + bank.getId(), token));
        JsonNode category = knowledge.get("categories").get(0);
        assertThat(category.get("objective").get("sampleCount").asInt())
                .as("放弃的模拟练习不能产生证据").isZero();
        assertThat(category.get("objective").get("level").asText()).isEqualTo("INSUFFICIENT");
    }

    @Test
    @DisplayName("已结束的会话不能放弃")
    void finishedSessionCannotBeAbandoned() throws Exception {
        QuestionBank bank = createBank("模拟库_" + unique(), teacher.getId());
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "题一", "A", 3, "语法");
        String token = token(student);
        JsonNode session = createSession(token, "SIMULATION", "RANDOM", bank.getId(), 1, "0.5000", 1800);
        long sid = session.get("id").asLong();
        data(postJson("/api/learning/sessions/" + sid + "/finish", token, null));

        JsonNode response = postJson("/api/learning/sessions/" + sid + "/abandon", token, null);
        assertThat(response.get("code").asInt()).isEqualTo(409);
    }

    @Test
    @DisplayName("自由练题放弃后保留已提交结果，未提交题不制造错误证据")
    void freeAbandonKeepsSubmittedResults() throws Exception {
        QuestionBank bank = createBank("模拟库_" + unique(), teacher.getId());
        Question wrong = createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "会做的", "A", 3, "语法");
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "没做的", "A", 3, "语法");
        String token = token(student);
        JsonNode session = createSession(token, "FREE", "RANDOM", bank.getId(), 2, null, null);
        long sid = session.get("id").asLong();

        long wrongItemId = 0;
        long untouchedId = 0;
        for (JsonNode item : session.get("items")) {
            if (item.get("questionId").asLong() == wrong.getId()) {
                wrongItemId = item.get("id").asLong();
            } else {
                untouchedId = item.get("id").asLong();
            }
        }
        data(postJson("/api/learning/sessions/" + sid + "/items/" + wrongItemId + "/submit", token,
                "{\"requestId\":\"" + uuid() + "\",\"answer\":\"B\",\"expectedVersion\":0}"));

        JsonNode abandoned = data(postJson("/api/learning/sessions/" + sid + "/abandon", token, null));
        assertThat(abandoned.get("status").asText()).isEqualTo("ABANDONED");
        JsonNode submitted = null;
        JsonNode untouched = null;
        for (JsonNode item : abandoned.get("items")) {
            if (item.get("id").asLong() == wrongItemId) {
                submitted = item;
            } else {
                untouched = item;
            }
        }
        assertThat(submitted).isNotNull();
        assertThat(submitted.get("verdict").asText()).isEqualTo("WRONG");
        assertThat(untouched.get("submitted").asBoolean()).isFalse();
        assertThat(untouched.get("verdict").isNull()).isTrue();
        assertThat(untouched.get("correctAnswer").isNull()).isTrue();

        JsonNode knowledge = data(getJson("/api/learning/knowledge?bankId=" + bank.getId(), token));
        JsonNode category = knowledge.get("categories").get(0);
        assertThat(category.get("objective").get("sampleCount").asInt())
                .as("只统计已提交的那一道").isEqualTo(1);
        assertThat(category.get("objective").get("correctCount").asInt()).isZero();
    }

    /** 把截止时间改到过去：模拟「时间到了但用户没交卷」。 */
    private void forceDeadlineIntoPast(long sessionId) {
        LearningSession session = sessionMapper.selectById(sessionId);
        session.setDeadlineAt(LocalDateTime.now().minusMinutes(5));
        sessionMapper.updateById(session);
        List<LearningSessionItem> items = itemMapper.selectBySession(sessionId, session.getUserId());
        assertThat(items).isNotEmpty();
    }
}
