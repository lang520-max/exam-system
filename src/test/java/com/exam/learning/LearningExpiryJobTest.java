package com.exam.learning;

import com.exam.common.constant.QuestionType;
import com.exam.entity.QuestionBank;
import com.exam.learning.application.LearningExpiryJob;
import com.exam.learning.persistence.LearningSessionMapper;
import com.exam.learning.persistence.entity.LearningSession;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 过期会话的定时结束。
 *
 * <p>测试档默认关闭定时任务（否则会跟时钟赛跑，断言随机失败），所以这里用独立上下文
 * 显式打开 {@code learning.scheduling-enabled}，再<b>手动触发</b>一次扫描 ——
 * 既能验证「到期会出分」，又不依赖真实等待。</p>
 */
@SpringBootTest(properties = {"learning.scheduling-enabled=true"})
@ActiveProfiles("test")
@DisplayName("个人刷题 · 超时结束")
class LearningExpiryJobTest extends LearningTestSupport {

    @Autowired
    private LearningExpiryJob expiryJob;
    @Autowired
    private org.springframework.context.ApplicationContext context;
    @Autowired
    private LearningSessionMapper sessionMapper;

    @Test
    @DisplayName("到期的模拟练习由扫描任务结束，并给出确定分数")
    void sweepClosesExpiredSessions() throws Exception {
        QuestionBank bank = createBank("超时库_" + unique(), teacher.getId());
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "超时题", "A", 3, "语法");
        String token = token(student);
        JsonNode session = createSession(token, "SIMULATION", "RANDOM", bank.getId(), 1, "0.5000", 300);
        long sid = session.get("id").asLong();
        long iid = session.get("items").get(0).get("id").asLong();
        data(putJson("/api/learning/sessions/" + sid + "/items/" + iid + "/draft", token,
                "{\"answer\":\"A\",\"expectedVersion\":0}"));

        // 时间到：把截止时间挪到 5 分钟前
        LearningSession entity = sessionMapper.selectById(sid);
        entity.setDeadlineAt(LocalDateTime.now().minusMinutes(5));
        sessionMapper.updateById(entity);

        int handled = expiryJob.sweepNow();
        assertThat(handled).isGreaterThanOrEqualTo(1);

        JsonNode closed = data(getJson("/api/learning/sessions/" + sid, token));
        assertThat(closed.get("status").asText()).isEqualTo("FINISHED");
        assertThat(closed.get("knownScore").asText()).isEqualTo("3.00");

        // 再扫一次不会有变化：已经结束的会话不再处理
        int again = expiryJob.sweepNow();
        assertThat(again).isZero();

        // 手动交卷也是幂等的，分数不会翻倍
        JsonNode manual = data(postJson("/api/learning/sessions/" + sid + "/finish", token, null));
        assertThat(manual.get("knownScore").asText()).isEqualTo("3.00");
    }

    @Test
    @DisplayName("学习调度与旧考试的调度开关解耦：考试清理关闭时学习仍能过期结束")
    void learningSchedulingDoesNotDependOnExamScheduler() {
        // 测试档 app.exam.scheduling-enabled=false -> 旧考试的 @EnableScheduling 配置不存在
        assertThat(context.getBeanNamesForType(com.exam.config.SchedulingConfig.class))
                .as("不能为了开学习而顺手打开旧考试的定时任务").isEmpty();
        assertThat(context.getBeanNamesForType(LearningExpiryJob.class))
                .as("学习过期任务由自己的调度线程驱动").hasSize(1);
        assertThat(expiryJob.sweepNow()).isGreaterThanOrEqualTo(0);
    }

    @Test
    @DisplayName("未到期的会话不会被扫描任务提前结束")
    void sweepIgnoresSessionsStillInProgress() throws Exception {
        QuestionBank bank = createBank("超时库_" + unique(), teacher.getId());
        createCategorizedQuestion(bank.getId(), QuestionType.SINGLE, 1, "还没到点", "A", 3, "语法");
        String token = token(student);
        JsonNode session = createSession(token, "SIMULATION", "RANDOM", bank.getId(), 1, "0.5000", 1800);
        long sid = session.get("id").asLong();

        expiryJob.sweepNow();
        JsonNode detail = data(getJson("/api/learning/sessions/" + sid, token));
        assertThat(detail.get("status").asText()).isEqualTo("ACTIVE");
    }
}
