package com.exam.learning;

import com.exam.common.constant.QuestionType;
import com.exam.entity.Question;
import com.exam.entity.QuestionBank;
import com.exam.learning.persistence.LearningSessionItemMapper;
import com.exam.learning.persistence.entity.LearningSessionItem;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** 知识点近期表现与推荐规则（用真实提交构造证据，不 mock 统计）。 */
@DisplayName("个人刷题 · 表现分析与推荐")
class LearningMasteryAndRecommendationTest extends LearningTestSupport {

    @Autowired
    private LearningSessionItemMapper itemMapper;
    @Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    @Test
    @DisplayName("蒙对的正确率仍是 100%，但加权表现达不到「较稳」")
    void guessedCorrectDoesNotLookStable() throws Exception {
        QuestionBank bank = createBank("表现库_" + unique(), teacher.getId());
        for (int i = 0; i < 5; i++) {
            createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "题" + i, "A", 5, "语法");
        }
        String token = token(student);
        JsonNode session = createSession(token, "FREE", "RANDOM", bank.getId(), 5, null, null);
        long sid = session.get("id").asLong();

        int index = 0;
        for (JsonNode item : session.get("items")) {
            // 前 3 题正常答对，后 2 题答对但标注「蒙的」
            String confidence = index >= 3 ? "GUESSED" : "NORMAL";
            data(postJson("/api/learning/sessions/" + sid + "/items/" + item.get("id").asLong() + "/submit",
                    token, "{\"requestId\":\"" + uuid() + "\",\"answer\":\"A\",\"confidence\":\""
                            + confidence + "\",\"expectedVersion\":0}"));
            index++;
        }
        // 把其中两题挪到昨天，满足「至少 2 个日期」的分级前提
        List<LearningSessionItem> items = itemMapper.selectBySession(sid, student.getId());
        for (int i = 0; i < 2; i++) {
            LearningSessionItem item = items.get(i);
            item.setSubmittedAt(LocalDateTime.now().minusDays(1));
            itemMapper.updateById(item);
        }

        JsonNode knowledge = data(getJson("/api/learning/knowledge?bankId=" + bank.getId(), token));
        JsonNode objective = knowledge.get("categories").get(0).get("objective");
        assertThat(objective.get("sampleCount").asInt()).isEqualTo(5);
        assertThat(objective.get("distinctDays").asInt()).isEqualTo(2);
        assertThat(objective.get("correctCount").asInt()).isEqualTo(5);
        assertThat(objective.get("accuracy").asText()).as("普通正确率就是 5/5").isEqualTo("1.0000");
        assertThat(objective.get("evidenceRate").asText())
                .as("(3×1 + 2×0.25)/5 = 0.70").isEqualTo("0.7000");
        assertThat(objective.get("level").asText())
                .as("蒙对不能算「近期表现较稳」").isEqualTo("DEVELOPING");
    }

    @Test
    @DisplayName("同一道题 48 小时内重做不重复计入独立表现")
    void repeatWithinCooldownDoesNotCountTwice() throws Exception {
        QuestionBank bank = createBank("表现库_" + unique(), teacher.getId());
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "同一题", "A", 5, "语法");
        String token = token(student);

        for (int round = 0; round < 2; round++) {
            JsonNode session = createSession(token, "FREE", "RANDOM", bank.getId(), 1, null, null);
            long sid = session.get("id").asLong();
            long iid = session.get("items").get(0).get("id").asLong();
            data(postJson("/api/learning/sessions/" + sid + "/items/" + iid + "/submit", token,
                    "{\"requestId\":\"" + uuid() + "\",\"answer\":\"A\",\"expectedVersion\":0}"));
        }

        JsonNode knowledge = data(getJson("/api/learning/knowledge?bankId=" + bank.getId(), token));
        JsonNode objective = knowledge.get("categories").get(0).get("objective");
        assertThat(objective.get("sampleCount").asInt()).isEqualTo(1);
        assertThat(objective.get("level").asText()).isEqualTo("INSUFFICIENT");
    }

    @Test
    @DisplayName("不足 5 题只显示记录不足，不编造分级")
    void insufficientEvidenceStaysInsufficient() throws Exception {
        QuestionBank bank = createBank("表现库_" + unique(), teacher.getId());
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "题一", "A", 5, "语法");
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "题二", "A", 5, "语法");
        String token = token(student);
        JsonNode session = createSession(token, "FREE", "RANDOM", bank.getId(), 2, null, null);
        long sid = session.get("id").asLong();
        for (JsonNode item : session.get("items")) {
            data(postJson("/api/learning/sessions/" + sid + "/items/" + item.get("id").asLong() + "/submit",
                    token, "{\"requestId\":\"" + uuid() + "\",\"answer\":\"A\",\"expectedVersion\":0}"));
        }
        JsonNode objective = data(getJson("/api/learning/knowledge?bankId=" + bank.getId(), token))
                .get("categories").get(0).get("objective");
        assertThat(objective.get("sampleCount").asInt()).isEqualTo(2);
        assertThat(objective.get("level").asText()).isEqualTo("INSUFFICIENT");
        assertThat(objective.get("accuracy").asText()).isEqualTo("1.0000");
    }

    @Test
    @DisplayName("48 小时内练过的题不进推荐，但随机练习仍可主动重练")
    void cooldownOnlyAppliesToRecommendation() throws Exception {
        QuestionBank bank = createBank("推荐库_" + unique(), teacher.getId());
        Question question = createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1,
                "刚练过的题", "A", 5, "语法");
        String token = token(student);
        JsonNode first = createSession(token, "FREE", "RANDOM", bank.getId(), 1, null, null);
        long sid = first.get("id").asLong();
        long iid = first.get("items").get(0).get("id").asLong();
        data(postJson("/api/learning/sessions/" + sid + "/items/" + iid + "/submit", token,
                "{\"requestId\":\"" + uuid() + "\",\"answer\":\"A\",\"expectedVersion\":0}"));

        JsonNode recommended = postJson("/api/learning/sessions", token, """
                {"requestId":"%s","mode":"FREE","strategy":"RECOMMENDED",
                 "source":{"kind":"BANK","bankId":%d},"count":1}
                """.formatted(uuid(), bank.getId()));
        assertThat(recommended.get("code").asInt()).isEqualTo(409);
        assertThat(recommended.get("message").asText()).startsWith("[POOL_EMPTY]");

        JsonNode random = createSession(token, "FREE", "RANDOM", bank.getId(), 1, null, null);
        assertThat(random.get("items").get(0).get("questionId").asLong()).isEqualTo(question.getId());
        assertThat(random.get("items").get(0).get("recommendationReason").asText()).isEqualTo("RANDOM");
    }

    @Test
    @DisplayName("推荐严格遵守知识点范围，不自作主张跨范围补题")
    void recommendationRespectsCategoryScope() throws Exception {
        QuestionBank bank = createBank("推荐库_" + unique(), teacher.getId());
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "语法题", "A", 5, "语法");
        Question vocabulary = createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1,
                "词汇题", "A", 5, "词汇");
        String token = token(student);

        JsonNode session = data(postJson("/api/learning/sessions", token, """
                {"requestId":"%s","mode":"FREE","strategy":"RECOMMENDED",
                 "source":{"kind":"BANK","bankId":%d,"category":"词汇"},"count":2}
                """.formatted(uuid(), bank.getId())));
        assertThat(session.get("actualCount").asInt()).isEqualTo(1);
        assertThat(session.get("shortage").asBoolean()).as("范围里只有一道题就只给一道").isTrue();
        assertThat(session.get("items").get(0).get("questionId").asLong()).isEqualTo(vocabulary.getId());
        assertThat(session.get("items").get(0).get("category").asText()).isEqualTo("词汇");
    }

    @Test
    @DisplayName("复习信号看独立表现：短期重做做对不能抹掉错题信号")
    void reviewSignalUsesIndependentEvidence() throws Exception {
        QuestionBank bank = createBank("复习信号_" + unique(), teacher.getId());
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "会反复错的题", "A", 5, "语法");
        String token = token(student);

        // ① 6 天前做错
        submitOnce(bank, token, "B");
        backdateAll(bank, token, LocalDateTime.now().minusDays(6));
        assertThat(recommendReason(bank, token)).as("错题应进入到期复习").isEqualTo("DUE_REVIEW");

        // ② 1 小时后（还记着答案）重做做对：这不是独立表现
        submitOnce(bank, token, "A");
        backdateLatest(bank, token, LocalDateTime.now().minusDays(6).plusHours(1));
        assertThat(recommendReason(bank, token))
                .as("短间隔做对不能抹掉错题信号").isEqualTo("DUE_REVIEW");

        // ③ 与上一次相隔超过 48 小时的独立做对：真正掌握后信号清除
        //    （②在 6 天前 +1h，所以这里必须晚于「6 天前 + 49h」，否则仍不算独立）
        submitOnce(bank, token, "A");
        backdateLatest(bank, token, LocalDateTime.now().minusDays(4).plusHours(2));
        assertThat(recommendReason(bank, token))
                .as("独立做对后不再列为到期复习").isEqualTo("OTHER");
    }

    @Test
    @DisplayName("标记「不会」的知识点优先被推荐，原因是 WEAK")
    void unfamiliarPreferenceDrivesWeakRecommendation() throws Exception {
        QuestionBank bank = createBank("推荐库_" + unique(), teacher.getId());
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "语法题", "A", 5, "语法");
        String token = token(student);
        data(putJson("/api/learning/knowledge/preference", token,
                "{\"bankId\":" + bank.getId() + ",\"category\":\"语法\",\"selfLevel\":\"UNFAMILIAR\","
                        + "\"expectedVersion\":null}"));

        JsonNode session = data(postJson("/api/learning/sessions", token, """
                {"requestId":"%s","mode":"FREE","strategy":"RECOMMENDED",
                 "source":{"kind":"BANK","bankId":%d},"count":1}
                """.formatted(uuid(), bank.getId())));
        assertThat(session.get("items").get(0).get("recommendationReason").asText()).isEqualTo("WEAK");
    }

    @Test
    @DisplayName("按题型与难度筛选：没有匹配项时 409，不跨条件补题")
    void recommendationRespectsTypeAndDifficulty() throws Exception {
        QuestionBank bank = createBank("推荐库_" + unique(), teacher.getId());
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "简单单选", "A", 5, "语法");
        String token = token(student);

        JsonNode noMatch = postJson("/api/learning/sessions", token, """
                {"requestId":"%s","mode":"FREE","strategy":"RECOMMENDED",
                 "source":{"kind":"BANK","bankId":%d,"type":4,"difficulty":3},"count":3}
                """.formatted(uuid(), bank.getId()));
        assertThat(noMatch.get("code").asInt()).isEqualTo(409);
        assertThat(noMatch.get("message").asText()).startsWith("[POOL_EMPTY]");

        JsonNode matched = data(postJson("/api/learning/sessions", token, """
                {"requestId":"%s","mode":"FREE","strategy":"RECOMMENDED",
                 "source":{"kind":"BANK","bankId":%d,"type":0,"difficulty":1},"count":3}
                """.formatted(uuid(), bank.getId())));
        assertThat(matched.get("actualCount").asInt()).isEqualTo(1);
        assertThat(matched.get("shortage").asBoolean()).isTrue();
    }

    @Test
    @DisplayName("主观题自评只影响复习优先级，不混入客观题正确率")
    void subjectiveSelfGradeDoesNotPolluteObjectiveStats() throws Exception {
        QuestionBank bank = createBank("表现库_" + unique(), teacher.getId());
        createSubjectiveQuestion(bank.getId(), "简答题", "参考答案", 10, "语法", null);
        String token = token(student);
        JsonNode session = createSession(token, "FREE", "RANDOM", bank.getId(), 1, null, null);
        long sid = session.get("id").asLong();
        JsonNode item = session.get("items").get(0);
        long iid = item.get("id").asLong();
        JsonNode submitted = data(postJson("/api/learning/sessions/" + sid + "/items/" + iid + "/submit",
                token, "{\"requestId\":\"" + uuid() + "\",\"answer\":\"作答\",\"expectedVersion\":0}"));
        data(putJson("/api/learning/sessions/" + sid + "/items/" + iid + "/self-grade", token,
                "{\"awardedScore\":\"4.00\",\"expectedVersion\":" + submitted.get("version").asLong() + "}"));

        JsonNode category = data(getJson("/api/learning/knowledge?bankId=" + bank.getId(), token))
                .get("categories").get(0);
        assertThat(category.get("objective").get("sampleCount").asInt())
                .as("主观题不进客观题样本").isZero();
        assertThat(category.get("subjective").get("evaluatedCount").asInt()).isEqualTo(1);
        assertThat(category.get("subjective").get("pendingCount").asInt()).isZero();
    }

    /** 在一个新的 FREE 会话里提交唯一一道题。 */
    private void submitOnce(QuestionBank bank, String token, String answer) throws Exception {
        JsonNode session = createSession(token, "FREE", "RANDOM", bank.getId(), 1, null, null);
        long sid = session.get("id").asLong();
        long iid = session.get("items").get(0).get("id").asLong();
        data(postJson("/api/learning/sessions/" + sid + "/items/" + iid + "/submit", token,
                "{\"requestId\":\"" + uuid() + "\",\"answer\":\"" + answer + "\",\"expectedVersion\":0}"));
    }

    /** 把这个题库下该用户全部作答时间挪到指定时刻。 */
    private void backdateAll(QuestionBank bank, String token, LocalDateTime at) {
        for (LearningSessionItem item : allItems(bank)) {
            item.setSubmittedAt(at);
            itemMapper.updateById(item);
        }
    }

    /** 只挪最近一条（按 item id 最大）的作答时间。 */
    private void backdateLatest(QuestionBank bank, String token, LocalDateTime at) {
        LearningSessionItem latest = null;
        for (LearningSessionItem item : allItems(bank)) {
            if (latest == null || item.getId() > latest.getId()) {
                latest = item;
            }
        }
        if (latest != null) {
            latest.setSubmittedAt(at);
            itemMapper.updateById(latest);
        }
    }

    private java.util.List<LearningSessionItem> allItems(QuestionBank bank) {
        return jdbcTemplate.query("SELECT id FROM learning_session_item WHERE user_id = ? AND bank_id = ?",
                (rs, rowNum) -> itemMapper.selectById(rs.getLong("id")), student.getId(), bank.getId());
    }

    private String recommendReason(QuestionBank bank, String token) throws Exception {
        JsonNode session = data(postJson("/api/learning/sessions", token, """
                {"requestId":"%s","mode":"FREE","strategy":"RECOMMENDED",
                 "source":{"kind":"BANK","bankId":%d},"count":1}
                """.formatted(uuid(), bank.getId())));
        return session.get("items").get(0).get("recommendationReason").asText();
    }
}
