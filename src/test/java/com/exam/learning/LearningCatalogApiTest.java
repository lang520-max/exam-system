package com.exam.learning;

import java.math.BigDecimal;
import com.exam.common.constant.QuestionType;
import com.exam.entity.Exam;
import com.exam.entity.Question;
import com.exam.entity.User;
import com.exam.mapper.ExamMapper;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

/** 学习页的只读数据与知识点自评。 */
@DisplayName("个人刷题 · 设置/题库/试卷/知识点")
class LearningCatalogApiTest extends LearningTestSupport {

    @Autowired
    private ExamMapper examMapper;

    @Test
    @DisplayName("配置接口返回规则版本与上限")
    void configExposesRuleVersions() throws Exception {
        JsonNode config = data(getJson("/api/learning/config", token(student)));
        assertThat(config.get("enabled").asBoolean()).isTrue();
        assertThat(config.get("aiEnabled").asBoolean()).isFalse();
        assertThat(config.get("defaultPenaltyRatio").asText()).isEqualTo("0.5000");
        assertThat(config.get("maxRandomCount").asInt()).isEqualTo(50);
        assertThat(config.get("maxPaperCount").asInt()).isEqualTo(200);
        assertThat(config.get("scoreRuleVersion").asText()).isEqualTo("learning-score-v1");
        assertThat(config.get("masteryRuleVersion").asText()).isEqualTo("learning-mastery-v1");
        assertThat(config.get("recommendationRuleVersion").asText()).isEqualTo("learning-recommend-v1");
    }

    @Test
    @DisplayName("题库列表只包含有启用题的库，并给出可用题量")
    void banksOnlyListBanksWithEnabledQuestions() throws Exception {
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "题1", "A", 5, "语法");
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "题2", "A", 5, "语法");
        Question disabled = createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "停用题", "A", 5, "语法");
        disabled.setStatus(0);
        questionMapper.updateById(disabled);
        // 空题库不该出现
        createBank("空题库_" + unique(), teacher.getId());

        JsonNode banks = data(getJson("/api/learning/banks", token(student)));
        JsonNode mine = null;
        for (JsonNode node : banks) {
            if (node.get("id").asLong() == bank.getId()) {
                mine = node;
            }
        }
        assertThat(mine).as("当前题库应出现在列表里").isNotNull();
        assertThat(mine.get("total").asInt()).as("只数启用题").isEqualTo(2);
        assertThat(mine.get("subject").asText()).isEqualTo(bank.getSubject());
        for (JsonNode node : banks) {
            assertThat(node.get("total").asInt()).isPositive();
        }
    }

    @Test
    @DisplayName("知识点列表：未分类排在最后且不允许自评，无证据时等级为记录不足")
    void knowledgeListsCategoriesWithHonestDefaults() throws Exception {
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "语法题1", "A", 5, "语法");
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "语法题2", "A", 5, "语法");
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "无分类题", "A", 5, null);

        JsonNode knowledge = data(getJson("/api/learning/knowledge?bankId=" + bank.getId(), token(student)));
        assertThat(knowledge.get("ruleVersion").asText()).isEqualTo("learning-mastery-v1");
        JsonNode categories = knowledge.get("categories");
        assertThat(categories).hasSize(2);

        JsonNode grammar = categories.get(0);
        assertThat(grammar.get("category").asText()).isEqualTo("语法");
        assertThat(grammar.get("availableCount").asInt()).isEqualTo(2);
        assertThat(grammar.get("canSetPreference").asBoolean()).isTrue();
        assertThat(grammar.get("selfLevel").asText()).isEqualTo("UNSET");
        assertThat(grammar.get("preferenceVersion").isNull()).isTrue();
        assertThat(grammar.get("objective").get("level").asText()).isEqualTo("INSUFFICIENT");
        assertThat(grammar.get("objective").get("accuracy").isNull()).as("没练过不能显示 0%").isTrue();
        assertThat(grammar.get("objective").get("evidenceRate").isNull()).isTrue();

        JsonNode uncategorized = categories.get(1);
        assertThat(uncategorized.get("category").isNull()).isTrue();
        assertThat(uncategorized.get("canSetPreference").asBoolean()).isFalse();
    }

    @Test
    @DisplayName("知识点自评：首次写入、版本递增、过期版本 409、UNSET 删除")
    void preferenceLifecycle() throws Exception {
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "语法题", "A", 5, "语法");
        String token = token(student);
        String url = "/api/learning/knowledge/preference";

        JsonNode created = data(putJson(url, token,
                "{\"bankId\":" + bank.getId() + ",\"category\":\"语法\",\"selfLevel\":\"UNFAMILIAR\","
                        + "\"expectedVersion\":null}"));
        assertThat(created.get("selfLevel").asText()).isEqualTo("UNFAMILIAR");
        assertThat(created.get("preferenceVersion").asLong()).isZero();

        JsonNode updated = data(putJson(url, token,
                "{\"bankId\":" + bank.getId() + ",\"category\":\"语法\",\"selfLevel\":\"REVIEW\","
                        + "\"expectedVersion\":0}"));
        assertThat(updated.get("selfLevel").asText()).isEqualTo("REVIEW");
        assertThat(updated.get("preferenceVersion").asLong()).isEqualTo(1);

        JsonNode stale = putJson(url, token,
                "{\"bankId\":" + bank.getId() + ",\"category\":\"语法\",\"selfLevel\":\"FAMILIAR\","
                        + "\"expectedVersion\":0}");
        assertThat(stale.get("code").asInt()).isEqualTo(409);
        assertThat(stale.get("message").asText()).startsWith("[VERSION_CONFLICT]");

        JsonNode removed = data(putJson(url, token,
                "{\"bankId\":" + bank.getId() + ",\"category\":\"语法\",\"selfLevel\":\"UNSET\","
                        + "\"expectedVersion\":1}"));
        assertThat(removed.get("selfLevel").asText()).isEqualTo("UNSET");
        assertThat(removed.get("preferenceVersion").isNull()).isTrue();

        JsonNode knowledge = data(getJson("/api/learning/knowledge?bankId=" + bank.getId(), token));
        assertThat(knowledge.get("categories").get(0).get("selfLevel").asText()).isEqualTo("UNSET");
    }

    @Test
    @DisplayName("不存在的知识点不能自评")
    void preferenceRejectsUnknownCategory() throws Exception {
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "语法题", "A", 5, "语法");
        JsonNode response = putJson("/api/learning/knowledge/preference", token(student),
                "{\"bankId\":" + bank.getId() + ",\"category\":\"拼错的知识点\","
                        + "\"selfLevel\":\"REVIEW\",\"expectedVersion\":null}");
        assertThat(response.get("code").asInt()).isEqualTo(400);
        assertThat(response.get("message").asText()).startsWith("[VALIDATION]");
    }

    @Test
    @DisplayName("别人的自评不可见：各人按自己的记录返回")
    void preferencesAreScopedToOwner() throws Exception {
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "语法题", "A", 5, "语法");
        User other = createUser("other_" + unique(), "另一位学生", 2);

        data(putJson("/api/learning/knowledge/preference", token(student),
                "{\"bankId\":" + bank.getId() + ",\"category\":\"语法\",\"selfLevel\":\"UNFAMILIAR\","
                        + "\"expectedVersion\":null}"));

        JsonNode otherKnowledge = data(getJson("/api/learning/knowledge?bankId=" + bank.getId(),
                token(other)));
        assertThat(otherKnowledge.get("categories").get(0).get("selfLevel").asText()).isEqualTo("UNSET");
    }

    @Test
    @DisplayName("试卷列表：学生看不到草稿卷，教师能看到自己创建的草稿")
    void papersRespectExistingVisibilityRules() throws Exception {
        Question question = createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1,
                "卷内题", "A", 10, "语法");
        Exam draft = buildExam("草稿卷_" + unique(), 0, teacher.getId(), question.getId(), 10);
        Exam published = buildExam("已发布卷_" + unique(), 1, teacher.getId(), question.getId(), 10);

        JsonNode studentPapers = data(getJson("/api/learning/papers?bankId=" + bank.getId(), token(student)));
        assertThat(idsOf(studentPapers)).contains(published.getId()).doesNotContain(draft.getId());

        JsonNode teacherPapers = data(getJson("/api/learning/papers?bankId=" + bank.getId(), token(teacher)));
        assertThat(idsOf(teacherPapers)).contains(draft.getId(), published.getId());

        for (JsonNode paper : studentPapers) {
            if (paper.get("id").asLong() == published.getId()) {
                assertThat(paper.get("questionCount").asInt()).isEqualTo(1);
                assertThat(paper.get("totalScore").asInt()).isEqualTo(10);
                assertThat(paper.has("questionSnapshot")).as("只返回元信息").isFalse();
            }
        }
    }

    private java.util.List<Long> idsOf(JsonNode papers) {
        java.util.List<Long> ids = new java.util.ArrayList<>();
        papers.forEach(node -> ids.add(node.get("id").asLong()));
        return ids;
    }

    private Exam buildExam(String title, int status, Long createdBy, Long questionId, int score) {
        Exam exam = new Exam();
        exam.setTitle(title);
        exam.setBankId(bank.getId());
        exam.setDuration(45);
        exam.setTotalScore(BigDecimal.valueOf(score));
        exam.setPassScore(BigDecimal.valueOf(score / 2));
        exam.setPaperType("模拟卷");
        exam.setQuestionSnapshot("[{\"questionId\":" + questionId + ",\"score\":" + score + "}]");
        exam.setStatus(status);
        exam.setCreatedBy(createdBy);
        examMapper.insert(exam);
        return examMapper.selectById(exam.getId());
    }
}
