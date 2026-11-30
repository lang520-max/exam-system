package com.exam.learning;

import java.math.BigDecimal;
import com.exam.entity.Exam;
import com.exam.mapper.ExamMapper;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

/** 独立审阅添加的契约回归；仅放在隔离审阅目录，预期暴露当前实现缺口。 */
class LearningReviewGapTest extends LearningTestSupport {
    @Autowired private ExamMapper examMapper;

    private JsonNode one(String token, String mode) throws Exception {
        var library = createBank("review_" + unique(), teacher.getId());
        createCategorizedQuestion(library.getId(), 0, 1, "review-question", "A", 3, "topic");
        return createSession(token, mode, "RANDOM", library.getId(), 1, null, mode.equals("SIMULATION") ? 300 : null);
    }
    private String path(JsonNode session) {
        return "/api/learning/sessions/" + session.path("id").asLong() + "/items/" + session.path("items").get(0).path("id").asLong();
    }
    @Test
    void missingVersionMustNotBypassOverwriteProtection() throws Exception {
        String token = token(student);
        var session = one(token, "FREE");
        data(putJson(path(session) + "/draft", token, "{\"answer\":\"A\",\"expectedVersion\":0}"));
        var stale = putJson(path(session) + "/draft", token, "{\"answer\":\"B\"}");
        assertThat(stale.path("code").asInt()).isEqualTo(400);
    }
    @Test
    void unansweredSimulationMustNotBecomeMasteryEvidence() throws Exception {
        String token = token(student);
        var session = one(token, "SIMULATION");
        data(postJson("/api/learning/sessions/" + session.path("id").asLong() + "/finish", token, null));
        var knowledge = data(getJson("/api/learning/knowledge?bankId=" + session.path("bankId").asLong(), token));
        assertThat(knowledge.path("categories").get(0).path("objective").path("sampleCount").asInt()).isZero();
    }
    @Test
    void originalSubmissionRetryMustStillWorkAfterFinishing() throws Exception {
        String token = token(student);
        var session = one(token, "FREE");
        String body = "{\"requestId\":\"" + uuid() + "\",\"answer\":\"A\",\"expectedVersion\":0}";
        data(postJson(path(session) + "/submit", token, body));
        data(postJson("/api/learning/sessions/" + session.path("id").asLong() + "/finish", token, null));
        assertThat(postJson(path(session) + "/submit", token, body).path("code").asInt()).isEqualTo(200);
    }
    @Test
    void freeSubmittedQuestionCanBeMarkedFromFinishedReview() throws Exception {
        String token = token(student);
        var session = one(token, "FREE");
        var item = data(postJson(path(session) + "/submit", token,
                "{\"requestId\":\"" + uuid() + "\",\"answer\":\"A\",\"expectedVersion\":0}"));
        data(postJson("/api/learning/sessions/" + session.path("id").asLong() + "/finish", token, null));
        assertThat(patchJson(path(session) + "/confidence", token,
                "{\"confidence\":\"GUESSED\",\"expectedVersion\":" + item.path("version").asLong() + "}")
                .path("code").asInt()).isEqualTo(200);
    }
    @Test
    void paperWithMissingQuestionMustFailRatherThanSilentlyShrink() throws Exception {
        var library = createBank("review-paper_" + unique(), teacher.getId());
        var question = createCategorizedQuestion(library.getId(), 0, 1, "paper-question", "A", 3, "topic");
        var exam = new Exam();
        exam.setBankId(library.getId()); exam.setTitle("review-paper"); exam.setDuration(90);
        exam.setTotalScore(BigDecimal.valueOf(6)); exam.setPassScore(BigDecimal.valueOf(3)); exam.setPaperType("模拟卷"); exam.setStatus(1);
        exam.setCreatedBy(teacher.getId());
        exam.setQuestionSnapshot("[{\"questionId\":" + question.getId() + ",\"score\":3},{\"questionId\":999999999,\"score\":3}]");
        examMapper.insert(exam);
        var response = postJson("/api/learning/sessions", token(student),
                "{\"requestId\":\"" + uuid() + "\",\"mode\":\"SIMULATION\",\"strategy\":\"PAPER\",\"source\":{\"kind\":\"PAPER\",\"examId\":" + exam.getId() + "}}");
        assertThat(response.path("code").asInt()).isEqualTo(409);
    }

    @Test
    void allWhitespaceSimulationAnswersAreExcludedFromEvidenceAndCooldown() throws Exception {
        String auth = token(student);
        var session = one(auth, "SIMULATION");
        data(putJson(path(session) + "/draft", auth, "{\"answer\":\" \\t\\n \",\"expectedVersion\":0}"));
        data(postJson("/api/learning/sessions/" + session.path("id").asLong() + "/finish", auth, null));
        var knowledge = data(getJson("/api/learning/knowledge?bankId=" + session.path("bankId").asLong(), auth));
        assertThat(knowledge.path("categories").get(0).path("objective").path("sampleCount").asInt()).isZero();
        var next = createSession(auth, "FREE", "RECOMMENDED", session.path("bankId").asLong(), 1, null, null);
        assertThat(next.path("items").get(0).path("recommendationReason").asText()).isEqualTo("UNSEEN");
    }
}
