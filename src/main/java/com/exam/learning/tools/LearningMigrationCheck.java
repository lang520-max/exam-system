package com.exam.learning.tools;

import lombok.extern.slf4j.Slf4j;
import org.flywaydb.core.Flyway;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * MySQL 8 迁移自检工具（只在显式开启时运行，正常启动不受影响）。
 *
 * <p>用途：在一个<b>独立临时库</b>上真实跑一遍 Flyway V1→V6，然后逐条验证
 * 「该成功的成功、该失败的失败」。开发机没有 MySQL，这一步只能在有 MySQL 8 的机器
 * （服务器临时库）上做 —— 这个类就是把那些检查固化成可重复执行的一步。</p>
 *
 * <p>用法（<b>不要指向 exam_system</b>）：</p>
 * <pre>
 * java -jar app.jar \
 *   --spring.main.web-application-type=none \
 *   --spring.flyway.enabled=false \
 *   --learning.enabled=false --learning.scheduling-enabled=false \
 *   --learning.migration-check.enabled=true \
 *   --spring.datasource.url='jdbc:mysql://127.0.0.1:3306/exam_migrate_check_xxx?...'
 * </pre>
 *
 * <p>退出码 0 = 全部通过，1 = 有失败项（输出里逐条列出）。</p>
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "learning.migration-check.enabled", havingValue = "true")
public class LearningMigrationCheck implements ApplicationRunner {

    private final DataSource dataSource;
    private final JdbcTemplate jdbcTemplate;
    private final List<String> failures = new ArrayList<>();
    private int passed = 0;

    public LearningMigrationCheck(DataSource dataSource, JdbcTemplate jdbcTemplate) {
        this.dataSource = dataSource;
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public void run(ApplicationArguments args) {
        // Refuse production BEFORE Flyway or any fixture writes.
        try (Connection c = dataSource.getConnection()) {
            String catalog = c.getCatalog();
            if (catalog == null || !catalog.matches("exam_migrate_check_[a-zA-Z0-9_]+")) {
                throw new IllegalStateException("迁移自检只允许 exam_migrate_check_* 临时库");
            }
        } catch (SQLException e) { throw new IllegalStateException("无法核对临时库", e); }
        System.out.println("=== 学习模块迁移自检开始 ===");
        try {
            Flyway flyway = Flyway.configure()
                    .dataSource(dataSource)
                    .locations("classpath:db/migration")
                    .load();
            var result = flyway.migrate();
            System.out.println("Flyway: 已应用 " + result.migrationsExecuted + " 个迁移，当前版本 "
                    + (result.targetSchemaVersion == null ? "-" : result.targetSchemaVersion));
            check("Flyway 迁移成功", true);
            check("重复迁移不执行新版本", flyway.migrate().migrationsExecuted == 0);
            flyway.validate();
            check("Flyway checksum 校验成功", true);
        } catch (Exception e) {
            check("Flyway 迁移成功", false, e.getMessage());
            finish();
            return;
        }

        checkHistory();
        check("V7 迁移记录 success=1", jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM flyway_schema_history WHERE version='7' AND success=1",Integer.class)==1);
        checkTables();
        checkIndexes();
        checkConstraints();
        finish();
    }

    private void checkHistory() {
        Integer v5 = jdbcTemplate.query(
                "SELECT COUNT(*) FROM flyway_schema_history WHERE version = '5' AND success = 1",
                rs -> rs.next() ? rs.getInt(1) : 0);
        check("V5 迁移记录 success=1", v5 != null && v5 == 1, "count=" + v5);
    }

    private void checkTables() {
        List<String> tables = jdbcTemplate.queryForList(
                "SELECT table_name FROM information_schema.tables "
                        + "WHERE table_schema = DATABASE() AND table_name LIKE 'learning\\_%' "
                        + "ORDER BY table_name", String.class);
        check("V5五张表和V6幂等表都在", tables.size() == 6, tables.toString());

        List<String> engines = jdbcTemplate.queryForList(
                "SELECT CONCAT(table_name, ':', engine) FROM information_schema.tables "
                        + "WHERE table_schema = DATABASE() AND table_name LIKE 'learning\\_%'", String.class);
        boolean allInnoDb = engines.stream().allMatch(s -> s.endsWith(":InnoDB"));
        check("全部为 InnoDB", allInnoDb, engines.toString());
    }

    private void checkIndexes() {
        List<String> indexes = jdbcTemplate.queryForList(
                "SELECT DISTINCT CONCAT(table_name, '.', index_name) FROM information_schema.statistics "
                        + "WHERE table_schema = DATABASE() AND table_name LIKE 'learning\\_%' "
                        + "AND index_name LIKE 'idx\\_%' ORDER BY 1", String.class);
        // V5 一共建了 8 个普通索引（session 2 + item 2 + ai 2 + 见下）
        System.out.println("索引：" + indexes);
        check("普通索引数量为 6（session 2 / item 2 / ai 2）", indexes.size() == 6, indexes.toString());
    }

    private void checkConstraints() {
        long userId = System.currentTimeMillis() % 1_000_000_000L;

        // ① 唯一键：同一用户重复 create_request_id 必须失败
        String insertSession = "INSERT INTO learning_session (user_id, bank_id, mode, strategy, "
                + "create_request_id, create_payload_hash, score_rule_version, recommendation_rule_version, "
                + "filter_json, requested_count, actual_count, full_score, started_at, updated_at) "
                + "VALUES (?, 1, 'FREE', 'RANDOM', ?, 'h', 'v1', 'v1', '{}', 1, 1, 3, NOW(3), NOW(3))";
        check("首次插入会话成功", tryInsert(insertSession, userId, "check-req-1"));
        check("同用户重复 create_request_id 被拒绝",
                rejects(1062, insertSession, userId, "check-req-1"));

        // ② CHECK：自由练题不允许扣分
        String freeWithPenalty = "INSERT INTO learning_session (user_id, bank_id, mode, strategy, "
                + "create_request_id, create_payload_hash, penalty_ratio, score_rule_version, "
                + "recommendation_rule_version, filter_json, requested_count, actual_count, full_score, "
                + "started_at, updated_at) "
                + "VALUES (?, 1, 'FREE', 'RANDOM', ?, 'h', 0.5, 'v1', 'v1', '{}', 1, 1, 3, NOW(3), NOW(3))";
        check("FREE + 扣分比例被 CHECK 拒绝", rejects(3819, freeWithPenalty, userId, "check-req-2"));

        // ③ 复合外键：item 的 user_id 与会话所有者不一致必须失败
        Long sessionId = jdbcTemplate.queryForObject(
                "SELECT id FROM learning_session WHERE user_id = ? AND create_request_id = 'check-req-1'",
                Long.class, userId);
        String itemSql = "INSERT INTO learning_session_item (session_id, user_id, position_no, question_id, "
                + "bank_id, question_type, difficulty, snapshot_json, snapshot_hash, question_version_hash, "
                + "full_score, recommendation_reason, updated_at) "
                + "VALUES (?, ?, 1, 1, 1, 0, 1, '{}', 'h', 'v', 3, 'RANDOM', NOW(3))";
        check("item 与会话所有者一致时可插入", tryInsert(itemSql, sessionId, userId));
        check("item 的 user_id 与会话不一致被外键拒绝", rejects(1452, itemSql.replace("?, ?, 1, 1", "?, ?, 2, 2"), sessionId, userId + 1));

        // ④ CHECK：非法 verdict 必须失败
        check("非法 verdict 被 CHECK 拒绝", rejects(3819,
                "UPDATE learning_session_item SET verdict = 'MAYBE' WHERE session_id = ?", sessionId));

        // ⑤ 负分可以写入（DECIMAL 精度）
        jdbcTemplate.update("UPDATE learning_session_item SET verdict='WRONG', signed_score=-1.50 "
                + "WHERE session_id = ?", sessionId);
        var score = jdbcTemplate.queryForObject(
                "SELECT signed_score FROM learning_session_item WHERE session_id = ?", java.math.BigDecimal.class,
                sessionId);
        check("负分 -1.50 可写入且精度正确", score != null && score.compareTo(new java.math.BigDecimal("-1.50")) == 0,
                String.valueOf(score));

        Integer itemCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM learning_session_item WHERE session_id=?", Integer.class, sessionId);
        check("非法插入未产生额外题目", itemCount != null && itemCount == 1);
        Integer sessionCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM learning_session WHERE user_id=?", Integer.class, userId);
        check("非法插入未产生额外会话", sessionCount != null && sessionCount == 1);

        check("V7允许今日任务",tryInsert(insertSession.replace("'RANDOM'","'DAILY'"),userId,"check-daily"));
        check("V7仍拒绝未知策略",rejects(3819,insertSession.replace("'RANDOM'","'INVALID'"),userId,"check-invalid"));

        // 清理本工具造的数据（只删自己 userId 的行）
        jdbcTemplate.update("DELETE FROM learning_session_item WHERE user_id = ?", userId);
        jdbcTemplate.update("DELETE FROM learning_session WHERE user_id = ?", userId);
        Integer left = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM learning_session WHERE user_id = ?", Integer.class, userId);
        check("自检数据已清理", left != null && left == 0, "left=" + left);
    }

    private boolean tryInsert(String sql, Object... args) {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement ps = connection.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            ps.executeUpdate();
            return true;
        } catch (SQLException e) {
            System.out.println("  （预期内失败：" + e.getMessage().split("\n")[0] + "）");
            return false;
        }
    }

    private boolean rejects(int expectedCode, String sql, Object... args) {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement ps = connection.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            ps.executeUpdate();
            return false;
        } catch (SQLException e) {
            System.out.println("  （预期内失败：" + e.getMessage().split("\n")[0] + "）");
            return e.getErrorCode() == expectedCode;
        }
    }

    private void check(String name, boolean ok) {
        check(name, ok, null);
    }

    private void check(String name, boolean ok, String detail) {
        if (ok) {
            passed++;
            System.out.println("  [PASS] " + name);
        } else {
            failures.add(name + (detail == null ? "" : " -> " + detail));
            System.out.println("  [FAIL] " + name + (detail == null ? "" : " -> " + detail));
        }
    }

    private void finish() {
        System.out.println("=== 自检结束：通过 " + passed + " 项，失败 " + failures.size() + " 项 ===");
        if (!failures.isEmpty()) {
            failures.forEach(f -> System.out.println("  失败：" + f));
        }
        System.exit(failures.isEmpty() ? 0 : 1);
    }

}
