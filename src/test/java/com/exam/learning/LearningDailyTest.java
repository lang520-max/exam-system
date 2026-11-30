package com.exam.learning;

import com.exam.entity.Question;
import com.exam.learning.support.LearningTime;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Map;
import static org.assertj.core.api.Assertions.assertThat;

class LearningDailyTest extends LearningTestSupport {
    @Autowired JdbcTemplate jdbc;
    @Autowired LearningTime time;
    @Autowired org.mybatis.spring.SqlSessionTemplate sqlSession;
    private String url(long bank) { return "/api/learning/daily?bankId="+bank+"&count=5"; }
    private String itemPath(JsonNode session) {
        return "/api/learning/sessions/"+session.path("id").asLong()+"/items/"+session.path("items").get(0).path("id").asLong();
    }
    private JsonNode attempt(String token,long bank,String answer,String confidence,LocalDateTime at) throws Exception {
        var session=createSession(token,"FREE","RANDOM",bank,1,null,null);
        data(postJson(itemPath(session)+"/submit",token,Map.of("requestId",uuid(),"answer",answer,"confidence",confidence,"expectedVersion",0)));
        jdbc.update("UPDATE learning_session_item SET submitted_at=? WHERE session_id=?",at,session.path("id").asLong());
        return session;
    }
    @Test void previewIsReadOnlyAndScopedAndDailyCreationIsIdempotent() throws Exception {
        var bank=createBank("daily_"+unique(),teacher.getId());
        for(int i=0;i<8;i++) createCategorizedQuestion(bank.getId(),0,1,"new"+i,"A",3,"chosen");
        createCategorizedQuestion(bank.getId(),0,1,"outside","A",3,"outside");
        String auth=token(student);
        int before=jdbc.queryForObject("SELECT COUNT(*) FROM learning_session",Integer.class);
        var preview=data(getJson(url(bank.getId())+"&category=chosen",auth));
        assertThat(preview.path("actualCount").asInt()).isEqualTo(5);
        assertThat(preview.path("unseenCount").asInt()).isEqualTo(5);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM learning_session",Integer.class)).isEqualTo(before);
        var body=Map.of("requestId",uuid(),"mode","FREE","strategy","DAILY","source",Map.of("kind","BANK","bankId",bank.getId(),"category","chosen"),"count",5);
        var session=data(postJson("/api/learning/sessions",auth,body));
        assertThat(session.path("strategy").asText()).isEqualTo("DAILY");
        assertThat(session.path("items")).hasSize(5);
        for (var item:session.path("items")) {
            assertThat(item.path("category").asText()).isEqualTo("chosen"); assertThat(item.path("correctAnswer").isNull()).isTrue();
            assertThat(item.path("analysis").isNull()).isTrue();
        }
        assertThat(data(postJson("/api/learning/sessions",auth,body)).path("id")).isEqualTo(session.path("id"));
        var plan=data(getJson(url(bank.getId()),auth));
        assertThat(plan.path("activeTasks").get(0).path("id")).isEqualTo(session.path("id"));
        assertThat(plan.path("activeTasks").get(0).path("submittedCount").asInt()).isZero();
    }
    @Test void immediateCorrectionKeepsWrongSignalAndIndependentRecoveryGrowsLater() throws Exception {
        var bank=createBank("gap_"+unique(),teacher.getId());
        createCategorizedQuestion(bank.getId(),0,1,"one","A",3,"topic");
        String auth=token(student); LocalDateTime t=time.now().minusDays(10);
        attempt(auth,bank.getId(),"B","NORMAL",t);
        attempt(auth,bank.getId(),"A","NORMAL",t.plusMinutes(1));
        var p=data(getJson(url(bank.getId()),auth));
        assertThat(p.path("availableDue").asInt()).isEqualTo(1);
        assertThat(p.path("reviews").get(0).path("signal").asText()).isEqualTo("WRONG");
        attempt(auth,bank.getId(),"A","NORMAL",t.plusDays(3));
        attempt(auth,bank.getId(),"A","NORMAL",t.plusDays(5));
        p=data(getJson(url(bank.getId()),auth));
        assertThat(p.path("reviews").get(0).path("dueAt").asText()).startsWith(t.plusDays(9).toLocalDate().toString());
    }
    @Test void futureReviewIsNotUsedToFillQuotaAndExactBoundaryIsDue() throws Exception {
        var bank=createBank("future_"+unique(),teacher.getId());
        createCategorizedQuestion(bank.getId(),0,1,"one","A",3,"topic");
        String auth=token(student);
        attempt(auth,bank.getId(),"A","NORMAL",time.now());
        var p=data(getJson(url(bank.getId()),auth));
        assertThat(p.path("actualCount").asInt()).isZero(); assertThat(p.path("shortage").asBoolean()).isTrue();
        assertThat(p.path("todayAnswered").asInt()).isEqualTo(1);
        jdbc.update("UPDATE learning_session_item SET submitted_at=? WHERE bank_id=?",time.now().minusHours(48),bank.getId());
        sqlSession.clearCache(); // JDBC fixture writes bypass MyBatis' transaction-local query cache.
        p=data(getJson(url(bank.getId()),auth));
        assertThat(p.path("dueCount").asInt()).isEqualTo(1);
    }
    @Test void subjectiveWaitsForSelfGradeAndConfidenceEditsRebuildSchedule() throws Exception {
        var bank=createBank("subjective_"+unique(),teacher.getId());
        createSubjectiveQuestion(bank.getId(),"explain","reference",3,"topic",null);
        String auth=token(student);
        var session=attempt(auth,bank.getId(),"my answer","NORMAL",time.now());
        var p=data(getJson(url(bank.getId()),auth));
        assertThat(p.path("scheduledCount").asInt()).isZero(); assertThat(p.path("todayPending").asInt()).isEqualTo(1);
        data(putJson(itemPath(session)+"/self-grade",auth,Map.of("expectedVersion",1,"awardedScore","1.50")));
        p=data(getJson(url(bank.getId()),auth));
        assertThat(p.path("scheduledCount").asInt()).isEqualTo(1); assertThat(p.path("todayPending").asInt()).isZero();
        assertThat(p.path("reviews").get(0).path("signal").asText()).isEqualTo("PARTIAL");
        data(putJson(itemPath(session)+"/self-grade",auth,Map.of("expectedVersion",2,"awardedScore","3.00")));
        data(patchJson(itemPath(session)+"/confidence",auth,Map.of("expectedVersion",3,"confidence","GUESSED")));
        p=data(getJson(url(bank.getId()),auth));
        assertThat(p.path("reviews").get(0).path("signal").asText()).isEqualTo("GUESSED");
    }
    @Test void userIsolationAndBlankSimulationCannotCreateReviews() throws Exception {
        var bank=createBank("isolation_"+unique(),teacher.getId());
        createCategorizedQuestion(bank.getId(),0,1,"one","A",3,"topic");
        String auth=token(student);
        var sim=createSession(auth,"SIMULATION","RANDOM",bank.getId(),1,null,300);
        data(postJson("/api/learning/sessions/"+sim.path("id").asLong()+"/finish",auth,null));
        var p=data(getJson(url(bank.getId()),auth));
        assertThat(p.path("unseenCount").asInt()).isEqualTo(1); assertThat(p.path("scheduledCount").asInt()).isZero();
        var other=createUser("other_"+unique(),"Other",2);
        attempt(token(other),bank.getId(),"B","NORMAL",time.now().minusDays(3));
        p=data(getJson(url(bank.getId()),auth));
        assertThat(p.path("unseenCount").asInt()).isEqualTo(1); assertThat(p.path("availableDue").asInt()).isZero();
    }
    @Test void editedQuestionIsNewVersionButScoreChangePreservesSchedule() throws Exception {
        var bank=createBank("version_"+unique(),teacher.getId());
        Question q=createCategorizedQuestion(bank.getId(),0,1,"one","A",3,"topic");
        String auth=token(student);
        attempt(auth,bank.getId(),"A","NORMAL",time.now());
        q.setScore(BigDecimal.valueOf(5)); questionMapper.updateById(q);
        assertThat(data(getJson(url(bank.getId()),auth)).path("scheduledCount").asInt()).isEqualTo(1);
        q.setContent("changed question"); questionMapper.updateById(q);
        var p=data(getJson(url(bank.getId()),auth));
        assertThat(p.path("unseenCount").asInt()).isEqualTo(1); assertThat(p.path("scheduledCount").asInt()).isZero();
    }
    @Test void validationAndDailyOnlyFree() throws Exception {
        String auth=token(student);
        assertThat(getJson("/api/learning/daily?bankId=0",auth).path("code").asInt()).isEqualTo(400);
        assertThat(getJson("/api/learning/daily?bankId=99999999",auth).path("code").asInt()).isEqualTo(404);
        assertThat(getJson("/api/learning/daily?bankId=1&count=51",auth).path("code").asInt()).isEqualTo(400);
        assertThat(postJson("/api/learning/sessions",auth,Map.of("requestId",uuid(),"mode","SIMULATION","strategy","DAILY",
                "source",Map.of("kind","BANK","bankId",1))).path("code").asInt()).isEqualTo(400);
    }
    @Test void dailyGoalCountsDistinctQuestionsAndRejectsNewTaskOnceReached() throws Exception {
        var bank=createBank("goal_"+unique(),teacher.getId());
        createCategorizedQuestion(bank.getId(),0,1,"one","A",3,"topic");
        String auth=token(student);
        attempt(auth,bank.getId(),"B","NORMAL",time.now());
        attempt(auth,bank.getId(),"A","NORMAL",time.now());
        var p=data(getJson("/api/learning/daily?bankId="+bank.getId()+"&count=1",auth));
        assertThat(p.path("todayAnswered").asInt()).isEqualTo(1);
        assertThat(p.path("goalReached").asBoolean()).isTrue();
        assertThat(p.path("shortage").asBoolean()).isFalse();
        var result=postJson("/api/learning/sessions",auth,Map.of("requestId",uuid(),"mode","FREE","strategy","DAILY",
                "source",Map.of("kind","BANK","bankId",bank.getId()),"count",1));
        assertThat(result.path("code").asInt()).isEqualTo(409);
        assertThat(result.path("message").asText()).contains("DAILY_GOAL_REACHED");
    }
    @Test void scopeFiltersAndWeakPreferenceDetermineMixWithoutOutOfScopeQuestions() throws Exception {
        var bank=createBank("mix_"+unique(),teacher.getId());
        for(int i=0;i<10;i++) createCategorizedQuestion(bank.getId(),0,1,"weak"+i,"A",3,"weak");
        for(int i=0;i<10;i++) createCategorizedQuestion(bank.getId(),0,1,"new"+i,"A",3,"new");
        createCategorizedQuestion(bank.getId(),4,3,"out of scope","text",3,"weak");
        String auth=token(student);
        data(putJson("/api/learning/knowledge/preference",auth,Map.of("bankId",bank.getId(),"category","weak","selfLevel","UNFAMILIAR")));
        var p=data(getJson("/api/learning/daily?bankId="+bank.getId()+"&count=10&type=0&difficulty=1",auth));
        // No due reviews: the due quota is replenished from weak questions after the new allocation.
        assertThat(p.path("weakCount").asInt()).isEqualTo(8);
        assertThat(p.path("unseenCount").asInt()).isEqualTo(2);
        assertThat(p.path("actualCount").asInt()).isEqualTo(10);
    }
    @Test void historyBeyondFiveHundredRowsIsNotTruncated() throws Exception {
        var bank=createBank("paging_"+unique(),teacher.getId());
        createCategorizedQuestion(bank.getId(),0,1,"one","A",3,"topic");
        String auth=token(student);
        var original=attempt(auth,bank.getId(),"A","NORMAL",time.now().minusDays(4));
        long sid=original.path("id").asLong();
        // All 501 attempts have the same timestamp; the id tie-breaker must reach the final WRONG.
        String sessionSql="INSERT INTO learning_session (user_id,bank_id,mode,strategy,status,create_request_id,create_payload_hash,penalty_ratio,score_rule_version,recommendation_rule_version,filter_json,requested_count,actual_count,full_score,known_score,pending_count,score_finalized,started_at,updated_at,version) "
                +"SELECT user_id,bank_id,mode,strategy,status,?,create_payload_hash,penalty_ratio,score_rule_version,recommendation_rule_version,filter_json,requested_count,actual_count,full_score,known_score,pending_count,score_finalized,started_at,updated_at,version FROM learning_session WHERE id=?";
        for(int i=0;i<500;i++) {
            String req=uuid(); jdbc.update(sessionSql,req,sid);
            long copy=jdbc.queryForObject("SELECT id FROM learning_session WHERE user_id=? AND create_request_id=?",Long.class,student.getId(),req);
            jdbc.update("INSERT INTO learning_session_item(session_id,user_id,position_no,question_id,bank_id,category,question_type,difficulty,snapshot_json,snapshot_hash,question_version_hash,full_score,recommendation_reason,submitted_answer,confidence,verdict,submitted_at,updated_at,version) "
                    +"SELECT ?,user_id,position_no,question_id,bank_id,category,question_type,difficulty,snapshot_json,snapshot_hash,question_version_hash,full_score,recommendation_reason,submitted_answer,confidence,?,submitted_at,updated_at,version FROM learning_session_item WHERE session_id=?",copy,i==499 ? "WRONG" : "CORRECT",sid);
        }
        sqlSession.clearCache();
        var p=data(getJson(url(bank.getId()),auth));
        assertThat(p.path("reviews").get(0).path("signal").asText()).isEqualTo("WRONG");
        assertThat(p.path("availableDue").asInt()).isEqualTo(1);
    }
}
