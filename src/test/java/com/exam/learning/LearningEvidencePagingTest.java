package com.exam.learning;

import com.exam.common.constant.QuestionType;
import com.exam.entity.Question;
import com.exam.entity.QuestionBank;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 证据查询不能被「全库最近 N 条」截断。
 *
 * <p>构造：一个高频知识点刷 2500 条（超过旧的 2000 条上限），另一个知识点只有 3 条且时间更早，
 * 再加一个正好跨在 30 天窗口边界上的知识点。</p>
 *
 * <p>旧实现按时间倒序取 2000 条，早期那个知识点会被整体挤掉 —— 界面上表现为
 * 「我明明练过这个知识点，却显示记录不足」。这里锁死三条性质：</p>
 * <ul>
 *   <li>高频知识点只保留最近一次独立表现（1 条），不因为刷得多而虚增样本；</li>
 *   <li>低频知识点不会被高频知识点挤出结果；</li>
 *   <li>窗口起点前 1 小时的作答只作为冷却边界，窗口内 2 小时后的重做不算独立表现。</li>
 * </ul>
 */
@DisplayName("个人刷题 · 证据分页与窗口边界")
class LearningEvidencePagingTest extends LearningTestSupport {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private static final String SESSION_SQL = """
            INSERT INTO learning_session (id, user_id, bank_id, mode, strategy, status, create_request_id,
              create_payload_hash, penalty_ratio, score_rule_version, recommendation_rule_version, filter_json,
              requested_count, actual_count, full_score, known_score, pending_count, score_finalized,
              started_at, updated_at, version)
            VALUES (?, ?, ?, 'FREE', 'RANDOM', 'ACTIVE', ?, ?, 0, 'v1', 'v1', '{}', 1, 1, 5, 0, 0, 0, ?, ?, 0)
            """;

    private static final String ITEM_SQL = """
            INSERT INTO learning_session_item (id, session_id, user_id, position_no, question_id, bank_id,
              category, question_type, difficulty, snapshot_json, snapshot_hash, question_version_hash,
              full_score, recommendation_reason, confidence, submitted_answer, submitted_at, verdict,
              grading_source, awarded_score, signed_score, updated_at, version)
            VALUES (?, ?, ?, 1, ?, ?, ?, 0, 1, '{}', 'h', 'v1', 5, 'RANDOM', 'NORMAL', 'A', ?, ?, 'AUTO', 5, 5, ?, 0)
            """;

    @Test
    @DisplayName("超过 2000 条证据时，低频知识点仍在，样本数不被高频知识点带偏")
    void evidenceBeyondLimitIsStillComplete() throws Exception {
        QuestionBank bank = createBank("分页库_" + unique(), teacher.getId());
        // 低频知识点要有 3 道不同的题：独立表现是「每题每版本一条」，同一题刷 3 次仍然只有 1 条
        List<Question> lowFrequency = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            lowFrequency.add(createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1,
                    "低频题" + i, "A", 5, "低频知识点"));
        }
        Question highFrequency = createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1,
                "高频题", "A", 5, "高频知识点");
        Question boundary = createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1,
                "边界题", "A", 5, "边界知识点");

        LocalDateTime now = LocalDateTime.now();
        List<Object[]> sessions = new ArrayList<>();
        List<Object[]> items = new ArrayList<>();
        long base = 9_000_000L;
        long seq = 0;

        // 低频：3 天前 3 次（同一天，所以只算 3 个样本、1 天）
        for (int i = 0; i < 3; i++) {
            LocalDateTime at = now.minusDays(3).minusMinutes(i);
            addRow(sessions, items, base + seq, seq, student.getId(), bank.getId(),
                    lowFrequency.get(i).getId(), "低频知识点", at, i % 2 == 0 ? "CORRECT" : "WRONG");
            seq++;
        }
        // 高频：2 天前起每分钟一次，共 2500 次（远超旧的 2000 条上限）
        LocalDateTime start = now.minusDays(2);
        for (int i = 0; i < 2500; i++) {
            addRow(sessions, items, base + seq, seq, student.getId(), bank.getId(),
                    highFrequency.getId(), "高频知识点", start.plusMinutes(i), "CORRECT");
            seq++;
        }
        // 边界：窗口起点前 1 小时 + 起点后 1 小时，两次相隔 2 小时，都不该算独立表现
        LocalDateTime windowStart = now.minusDays(30);
        addRow(sessions, items, base + seq, seq, student.getId(), bank.getId(),
                boundary.getId(), "边界知识点", windowStart.minusHours(1), "CORRECT");
        seq++;
        addRow(sessions, items, base + seq, seq, student.getId(), bank.getId(),
                boundary.getId(), "边界知识点", windowStart.plusHours(1), "CORRECT");

        jdbcTemplate.batchUpdate(SESSION_SQL, sessions);
        jdbcTemplate.batchUpdate(ITEM_SQL, items);

        Integer total = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM learning_session_item WHERE user_id = ? AND bank_id = ?",
                Integer.class, student.getId(), bank.getId());
        assertThat(total).as("本用例至少要制造 2000 条以上证据").isGreaterThan(2000);

        JsonNode knowledge = data(getJson("/api/learning/knowledge?bankId=" + bank.getId(), token(student)));
        Map<String, JsonNode> byName = new HashMap<>();
        knowledge.get("categories").forEach(node -> byName.put(node.get("category").asText(), node));

        JsonNode low = byName.get("低频知识点").get("objective");
        assertThat(low.get("sampleCount").asInt())
                .as("低频知识点不能被高频知识点挤掉").isEqualTo(3);
        assertThat(low.get("correctCount").asInt()).isEqualTo(2);

        JsonNode high = byName.get("高频知识点").get("objective");
        assertThat(high.get("sampleCount").asInt())
                .as("同一题反复刷只保留最近一次独立表现").isEqualTo(1);

        JsonNode edge = byName.get("边界知识点").get("objective");
        assertThat(edge.get("sampleCount").asInt())
                .as("窗口起点前 1 小时的作答只作冷却边界，窗口内 2 小时后的重做不算独立")
                .isZero();
        assertThat(edge.get("level").asText()).isEqualTo("INSUFFICIENT");
    }

    private void addRow(List<Object[]> sessions, List<Object[]> items, long id, long seq,
                        Long userId, Long bankId, Long questionId, String category,
                        LocalDateTime submittedAt, String verdict) {
        Timestamp ts = Timestamp.valueOf(submittedAt);
        sessions.add(new Object[]{id, userId, bankId, "req-" + seq, "hash-" + seq, ts, ts});
        items.add(new Object[]{id, id, userId, questionId, bankId, category, ts, verdict, ts});
    }
}
