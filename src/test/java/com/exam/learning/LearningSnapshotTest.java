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

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 快照与版本哈希。
 *
 * <p>两条必须同时成立、方向相反的性质：</p>
 * <ul>
 *   <li>源题改了内容，<b>旧会话不变</b>（历史判分不能被今天的一次编辑改写）；</li>
 *   <li>新会话读<b>新版本</b>（否则学生会一直练到旧题）。</li>
 * </ul>
 *
 * <p>另外，只改分值不算新版本：{@code question_version_hash} 只哈希题目内容，
 * 否则「老师把这道题从 5 分调成 6 分」会让同一道题变成两个版本，
 * 48 小时冷却与「每题每版本保留最近独立表现」全部失效。</p>
 */
@DisplayName("个人刷题 · 题目快照稳定性")
class LearningSnapshotTest extends LearningTestSupport {

    @Autowired
    private LearningSessionItemMapper itemMapper;

    @Test
    @DisplayName("源题改动后旧会话内容、答案、满分都不变，新会话读新版本")
    void sourceChangesDoNotRewriteHistory() throws Exception {
        QuestionBank bank = createBank("快照库_" + unique(), teacher.getId());
        Question question = createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1,
                "旧题干", "A", 5, "语法");
        String token = token(student);

        JsonNode oldSession = createSession(token, "FREE", "RANDOM", bank.getId(), 1, null, null);
        long oldSid = oldSession.get("id").asLong();
        long oldIid = oldSession.get("items").get(0).get("id").asLong();
        assertThat(oldSession.get("items").get(0).get("content").asText()).isEqualTo("旧题干");

        // 教师改题：内容、答案、分值全变
        question.setContent("新题干");
        question.setAnswer("B");
        question.setScore(BigDecimal.valueOf(8));
        question.setAnalysis("新解析");
        questionMapper.updateById(question);

        JsonNode oldDetail = data(getJson("/api/learning/sessions/" + oldSid, token));
        assertThat(oldDetail.get("items").get(0).get("content").asText()).isEqualTo("旧题干");
        assertThat(oldDetail.get("items").get(0).get("fullScore").asText()).isEqualTo("5.00");
        assertThat(oldDetail.get("fullScore").asText()).isEqualTo("5.00");

        // 旧会话仍按旧答案判分：选 A 是「对」
        JsonNode submitted = data(postJson("/api/learning/sessions/" + oldSid + "/items/" + oldIid + "/submit",
                token, "{\"requestId\":\"" + uuid() + "\",\"answer\":\"A\",\"expectedVersion\":0}"));
        assertThat(submitted.get("verdict").asText()).isEqualTo("CORRECT");
        assertThat(submitted.get("correctAnswer").asText()).isEqualTo("A");

        JsonNode newSession = createSession(token, "FREE", "RANDOM", bank.getId(), 1, null, null);
        assertThat(newSession.get("items").get(0).get("content").asText()).isEqualTo("新题干");
        assertThat(newSession.get("items").get(0).get("fullScore").asText()).isEqualTo("8.00");
    }

    @Test
    @DisplayName("只改分值不改变题目版本哈希，但快照哈希会变")
    void scoreOnlyChangeKeepsQuestionVersionHash() throws Exception {
        QuestionBank bank = createBank("快照库_" + unique(), teacher.getId());
        Question question = createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 2,
                "分值会变的题", "A", 5, "语法");
        String token = token(student);

        long firstSid = createSession(token, "FREE", "RANDOM", bank.getId(), 1, null, null)
                .get("id").asLong();
        question.setScore(BigDecimal.valueOf(9));
        questionMapper.updateById(question);
        long secondSid = createSession(token, "FREE", "RANDOM", bank.getId(), 1, null, null)
                .get("id").asLong();

        List<LearningSessionItem> first = itemMapper.selectBySession(firstSid, student.getId());
        List<LearningSessionItem> second = itemMapper.selectBySession(secondSid, student.getId());
        assertThat(first).hasSize(1);
        assertThat(second).hasSize(1);

        assertThat(second.get(0).getQuestionVersionHash())
                .as("分值不属于题目版本").isEqualTo(first.get(0).getQuestionVersionHash());
        assertThat(second.get(0).getSnapshotHash())
                .as("完整快照包含分值，哈希应当不同").isNotEqualTo(first.get(0).getSnapshotHash());
        assertThat(second.get(0).getFullScore()).isEqualByComparingTo("9.00");
    }

    @Test
    @DisplayName("改内容才算新版本")
    void contentChangeCreatesNewQuestionVersion() throws Exception {
        QuestionBank bank = createBank("快照库_" + unique(), teacher.getId());
        Question question = createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 2,
                "原始题干", "A", 5, "语法");
        String token = token(student);
        long firstSid = createSession(token, "FREE", "RANDOM", bank.getId(), 1, null, null)
                .get("id").asLong();

        question.setContent("修订后的题干");
        questionMapper.updateById(question);
        long secondSid = createSession(token, "FREE", "RANDOM", bank.getId(), 1, null, null)
                .get("id").asLong();

        assertThat(itemMapper.selectBySession(secondSid, student.getId()).get(0).getQuestionVersionHash())
                .isNotEqualTo(itemMapper.selectBySession(firstSid, student.getId()).get(0).getQuestionVersionHash());
    }
}
