package com.exam.learning.domain;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import static org.assertj.core.api.Assertions.*;

class LearningSchemaTest {
    @Test
    void migrationCreatesFiveTablesAndProtectsDuplicateRequestsAndOwnerRelations() throws Exception {
        var ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:learning_schema;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V5__personal_learning.sql")).execute(ds);
        try (var connection = ds.getConnection(); var sql = connection.createStatement()) {
            var tables = sql.executeQuery("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='public' AND table_name LIKE 'learning_%'");
            tables.next();
            assertThat(tables.getInt(1)).isEqualTo(5);
            String insert = "INSERT INTO learning_session (id,user_id,bank_id,mode,strategy,create_request_id,create_payload_hash,score_rule_version,recommendation_rule_version,filter_json,requested_count,actual_count,full_score,started_at,updated_at) VALUES (1,1,1,'FREE','RANDOM','req-1','hash','v1','v1','{}',1,1,3,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)";
            sql.executeUpdate(insert);
            assertThatThrownBy(() -> sql.executeUpdate(insert.replace("VALUES (1,1,1", "VALUES (2,1,1"))).isInstanceOf(java.sql.SQLException.class);
            assertThatThrownBy(() -> sql.executeUpdate("UPDATE learning_session SET penalty_ratio=0.5 WHERE id=1")).isInstanceOf(java.sql.SQLException.class);
            String item = "INSERT INTO learning_session_item (session_id,user_id,position_no,question_id,bank_id,question_type,difficulty,snapshot_json,snapshot_hash,question_version_hash,full_score,recommendation_reason,updated_at) VALUES (1,1,1,1,1,0,1,'{}','hash','version',3,'RANDOM',CURRENT_TIMESTAMP)";
            sql.executeUpdate(item);
            assertThatThrownBy(() -> sql.executeUpdate(item.replace("VALUES (1,1,1,1,1", "VALUES (1,2,2,2,1")))
                    .isInstanceOf(java.sql.SQLException.class);
            sql.executeUpdate("UPDATE learning_session_item SET signed_score=-1.50");
            var score = sql.executeQuery("SELECT signed_score FROM learning_session_item");
            score.next();
            assertThat(score.getBigDecimal(1)).isEqualByComparingTo("-1.50");
        }
    }
}
