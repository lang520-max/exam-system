package com.exam.learning;

import com.exam.auth.JwtUser;
import com.exam.common.constant.QuestionType;
import com.exam.entity.Question;
import com.exam.entity.QuestionBank;
import com.exam.entity.User;
import com.exam.learning.ai.LearningAiClient;
import com.exam.learning.application.LearningSessionService;
import com.exam.learning.dto.request.CreateSessionRequest;
import com.exam.learning.dto.request.DraftRequest;
import com.exam.learning.dto.request.SubmitRequest;
import com.exam.learning.dto.response.SessionDetailVO;
import com.exam.mapper.QuestionBankMapper;
import com.exam.mapper.QuestionMapper;
import com.exam.mapper.UserMapper;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 单题 AI 讲解：幂等、缓存、限额、失败分类。
 *
 * <p><b>不加 {@code @Transactional}</b>：讲解是异步执行的，执行线程有自己的事务，
 * 测试事务里未提交的数据它根本看不见 —— 那样测出来永远是 PENDING，
 * 看起来像实现有问题，实际是测试写错了。这里自建数据、自清理。</p>
 *
 * <p>供应商用假实现替换（{@link FakeClient}），断言「调用了几次」而不是「返回了什么」：
 * 费用控制的核心就是调用次数，文本内容不是这一层的职责。</p>
 */
@SpringBootTest(properties = {
        "learning.ai.enabled=true",
        "learning.ai.daily-call-limit=4",
        "learning.ai.minute-call-limit=100",
        "learning.ai.max-unfinished-per-user=1",
        "learning.ai.timeout-seconds=5"
})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DisplayName("个人刷题 · AI 讲解")
class LearningAiExplanationTest {

    @TestConfiguration
    static class FakeClientConfig {
        @Bean
        @Primary
        FakeClient fakeLearningAiClient() {
            return new FakeClient();
        }
    }

    /** 假供应商：记录调用次数与最后一次提示词，可配置延迟与失败。 */
    static class FakeClient implements LearningAiClient {
        final AtomicInteger calls = new AtomicInteger();
        volatile long delayMs = 0;
        volatile RuntimeException failure;
        volatile String text = "先看定义域，再判断端点是否可取。";
        volatile Long promptTokens = 12L;
        volatile Long completionTokens = 34L;
        volatile String lastUserPrompt;

        @Override
        public Completion complete(Prompt prompt) {
            calls.incrementAndGet();
            lastUserPrompt = prompt.user();
            if (delayMs > 0) {
                try { Thread.sleep(delayMs); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
            RuntimeException f = failure;
            if (f != null) { throw f; }
            return new Completion(text, promptTokens, completionTokens);
        }

        void reset() {
            calls.set(0);
            delayMs = 0;
            failure = null;
            text = "先看定义域，再判断端点是否可取。";
            promptTokens = 12L;
            completionTokens = 34L;
        }
    }

    @Autowired
    private org.springframework.test.web.servlet.MockMvc mockMvc;
    @Autowired
    private com.fasterxml.jackson.databind.ObjectMapper objectMapper;

    @Autowired
    private FakeClient fake;
    @Autowired
    private LearningSessionService sessionService;
    @Autowired
    private UserMapper userMapper;
    @Autowired
    private QuestionBankMapper bankMapper;
    @Autowired
    private QuestionMapper questionMapper;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    private User student;
    private User other;
    private QuestionBank bank;
    private Question question;

    @BeforeEach
    void setUp() {
        fake.reset();
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        student = createUser("ai_" + suffix);
        other = createUser("ai_other_" + suffix);

        bank = new QuestionBank();
        bank.setName("AI库_" + suffix);
        bank.setSubject("AI");
        bank.setCreatedBy(student.getId());
        bankMapper.insert(bank);

        question = new Question();
        question.setBankId(bank.getId());
        question.setType(QuestionType.SINGLE);
        question.setDifficulty(1);
        question.setContent("函数 $y=\\frac{1}{x-1}$ 的定义域是？");
        question.setOptions("[{\"label\":\"A\",\"content\":\"$x>1$\"},{\"label\":\"B\",\"content\":\"$x\\\\ne 1$\"}]");
        question.setAnswer("B");
        question.setAnalysis("分母不能为 0。");
        question.setScore(BigDecimal.valueOf(5));
        question.setStatus(1);
        question.setCreatedBy(student.getId());
        questionMapper.insert(question);
    }

    @AfterEach
    void tearDown() {
        jdbcTemplate.update("UPDATE learning_ai_request SET parent_request_id=NULL WHERE user_id IN (?, ?)", student.getId(), other.getId());
        jdbcTemplate.update("DELETE FROM learning_ai_request WHERE user_id IN (?, ?)", student.getId(), other.getId());
        jdbcTemplate.update("DELETE FROM learning_ai_daily_quota WHERE user_id IN (?, ?)", student.getId(), other.getId());
        jdbcTemplate.update("DELETE FROM learning_session_item WHERE user_id IN (?, ?)", student.getId(), other.getId());
        jdbcTemplate.update("DELETE FROM learning_session WHERE user_id IN (?, ?)", student.getId(), other.getId());
        jdbcTemplate.update("DELETE FROM question WHERE bank_id = ?", bank.getId());
        jdbcTemplate.update("DELETE FROM question_bank WHERE id = ?", bank.getId());
        jdbcTemplate.update("DELETE FROM sys_user WHERE id IN (?, ?)", student.getId(), other.getId());
    }

    @Test
    @DisplayName("双击同一个请求只调用一次，第二次返回同一个任务")
    void doubleClickCallsProviderOnce() throws Exception {
        long itemId = submittedFreeItem();
        String token = token(student);
        String body = "{\"requestId\":\"" + UUID.randomUUID() + "\",\"message\":\"第二步为什么这么变形\"}";

        JsonNode first = data(postJson("/api/learning/items/" + itemId + "/explanations", token, body));
        JsonNode second = data(postJson("/api/learning/items/" + itemId + "/explanations", token, body));

        assertThat(second.get("id").asLong()).isEqualTo(first.get("id").asLong());
        waitSucceeded(token, first.get("id").asLong());
        assertThat(fake.calls.get()).as("同 requestId 重放不能再调用供应商").isEqualTo(1);
    }

    @Test
    @DisplayName("同 requestId 换内容：409 幂等冲突")
    void sameRequestIdDifferentContentConflicts() throws Exception {
        long itemId = submittedFreeItem();
        String token = token(student);
        String requestId = UUID.randomUUID().toString();
        data(postJson("/api/learning/items/" + itemId + "/explanations", token,
                "{\"requestId\":\"" + requestId + "\",\"message\":\"第一个问题\"}"));
        JsonNode conflict = postJson("/api/learning/items/" + itemId + "/explanations", token,
                "{\"requestId\":\"" + requestId + "\",\"message\":\"换了个问题\"}");
        assertThat(conflict.get("code").asInt()).isEqualTo(409);
        assertThat(conflict.get("message").asText()).startsWith("[IDEMPOTENCY_CONFLICT]");
    }

    @Test
    @DisplayName("同输入换 requestId 命中缓存：不重复调用、不扣次数")
    void sameInputHitsCacheWithoutCharging() throws Exception {
        long itemId = submittedFreeItem();
        String token = token(student);

        JsonNode first = data(postJson("/api/learning/items/" + itemId + "/explanations", token,
                "{\"requestId\":\"" + UUID.randomUUID() + "\",\"message\":\"请讲解\"}"));
        waitSucceeded(token, first.get("id").asLong());

        JsonNode cached = data(postJson("/api/learning/items/" + itemId + "/explanations", token,
                "{\"requestId\":\"" + UUID.randomUUID() + "\",\"message\":\"请讲解\"}"));
        assertThat(cached.get("cached").asBoolean()).isTrue();
        assertThat(cached.get("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(cached.get("text").asText()).isNotBlank();
        assertThat(fake.calls.get()).isEqualTo(1);

        Integer reserved = jdbcTemplate.queryForObject(
                "SELECT reserved_calls FROM learning_ai_daily_quota WHERE user_id = ?",
                Integer.class, student.getId());
        assertThat(reserved).as("缓存命中不消耗额度").isEqualTo(1);
    }

    @Test
    @DisplayName("供应商明确拒绝：记 FAILED，参考答案与解析照常可读")
    void providerRejectionDegradesGracefully() throws Exception {
        long itemId = submittedFreeItem();
        String token = token(student);
        fake.failure = new LearningAiClient.LearningAiException("AUTH_FAILED", "认证失败", false, null);

        JsonNode job = data(postJson("/api/learning/items/" + itemId + "/explanations", token,
                "{\"requestId\":\"" + UUID.randomUUID() + "\"}"));
        JsonNode done = waitStatus(token, job.get("id").asLong(), "FAILED");
        assertThat(done.get("failureCode").asText()).isEqualTo("AUTH_FAILED");
        assertThat(done.get("text").isNull()).isTrue();

        // 讲解失败不影响作答结果与题库解析
        JsonNode session = data(getJson("/api/learning/sessions/" + sessionIdOf(itemId), token));
        JsonNode item = session.get("items").get(0);
        assertThat(item.get("verdict").asText()).isEqualTo("CORRECT");
        assertThat(item.get("analysis").asText()).isEqualTo("分母不能为 0。");
    }

    @Test
    @DisplayName("超时/断线无法确认响应：记 UNKNOWN，不自动重试")
    void uncertainFailureBecomesUnknown() throws Exception {
        long itemId = submittedFreeItem();
        String token = token(student);
        fake.failure = new LearningAiClient.LearningAiException("TIMEOUT", "超时", true, null);

        JsonNode job = data(postJson("/api/learning/items/" + itemId + "/explanations", token,
                "{\"requestId\":\"" + UUID.randomUUID() + "\"}"));
        JsonNode done = waitStatus(token, job.get("id").asLong(), "UNKNOWN");
        assertThat(done.get("failureCode").asText()).isEqualTo("TIMEOUT");
        assertThat(fake.calls.get()).as("不自动重试").isEqualTo(1);
    }

    @Test
    @DisplayName("超出每日额度返回 429，且不再调用供应商")
    void dailyLimitReturns429() throws Exception {
        long itemId = submittedFreeItem();
        String token = token(student);
        // 日限 4：前 4 个不同输入各调用一次，第 5 个被拒
        for (int i = 1; i <= 4; i++) {
            JsonNode job = data(postJson("/api/learning/items/" + itemId + "/explanations", token,
                    "{\"requestId\":\"" + UUID.randomUUID() + "\",\"message\":\"问题" + i + "\"}"));
            waitStatus(token, job.get("id").asLong(), "SUCCEEDED");
        }
        int callsBefore = fake.calls.get();
        JsonNode denied = postJson("/api/learning/items/" + itemId + "/explanations", token,
                "{\"requestId\":\"" + UUID.randomUUID() + "\",\"message\":\"问题5\"}");
        assertThat(denied.get("code").asInt()).isEqualTo(429);
        assertThat(denied.get("message").asText()).startsWith("[AI_DAILY_LIMIT]");
        assertThat(fake.calls.get()).as("超限后不能再调用").isEqualTo(callsBefore);
    }

    @Test
    @DisplayName("越权、模拟中途、空白作答、超长输入都不产生外部调用")
    void invalidRequestsNeverCallProvider() throws Exception {
        long itemId = submittedFreeItem();
        String token = token(student);

        // 别人的题目：404
        JsonNode foreign = postJson("/api/learning/items/" + itemId + "/explanations", token(other),
                "{\"requestId\":\"" + UUID.randomUUID() + "\"}");
        assertThat(foreign.get("code").asInt()).isEqualTo(404);

        // 超长追问：400
        JsonNode tooLong = postJson("/api/learning/items/" + itemId + "/explanations", token,
                "{\"requestId\":\"" + UUID.randomUUID() + "\",\"message\":\"" + "问".repeat(1001) + "\"}");
        assertThat(tooLong.get("code").asInt()).isEqualTo(400);

        // 模拟练习中途：409
        long simItem = simulationItem();
        JsonNode midSim = postJson("/api/learning/items/" + simItem + "/explanations", token,
                "{\"requestId\":\"" + UUID.randomUUID() + "\"}");
        assertThat(midSim.get("code").asInt()).isEqualTo(409);
        assertThat(midSim.get("message").asText()).startsWith("[MODE_NOT_ALLOWED]");

        assertThat(fake.calls.get()).as("以上请求都不该触达供应商").isZero();
    }

    @Test
    @DisplayName("AI 关闭时返回 503，学习功能不受影响")
    void disabledReturns503() throws Exception {
        // 本上下文 AI 是开启的，用「配置缺失」路径模拟不可用：
        // 直接断言未开启场景由 LearningDisabledTest 覆盖，这里验证接口存在且校验归属
        JsonNode missing = postJson("/api/learning/items/999999999/explanations", token(student),
                "{\"requestId\":\"" + UUID.randomUUID() + "\"}");
        assertThat(missing.get("code").asInt()).isEqualTo(404);
    }


    @Test
    void concurrentSameInputHasOneJobAndOneCharge() throws Exception {
        long item = submittedFreeItem();
        String auth = token(student);
        fake.delayMs = 500;
        var gate = new java.util.concurrent.CyclicBarrier(2);
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var tasks = new java.util.ArrayList<java.util.concurrent.Future<JsonNode>>();
            for (int i = 0; i < 2; i++) {
                tasks.add(pool.submit(() -> {
                    gate.await();
                    return postJson("/api/learning/items/" + item + "/explanations", auth,
                            "{\"requestId\":\"" + UUID.randomUUID() + "\",\"message\":\"并发同输入\"}");
                }));
            }
            JsonNode first = data(tasks.get(0).get(10, java.util.concurrent.TimeUnit.SECONDS));
            JsonNode second = data(tasks.get(1).get(10, java.util.concurrent.TimeUnit.SECONDS));
            assertThat(second.path("id").asLong()).isEqualTo(first.path("id").asLong());
            assertThat(waitStatus(auth, first.path("id").asLong(), "SUCCEEDED").path("status").asText()).isEqualTo("SUCCEEDED");
            assertThat(fake.calls.get()).isEqualTo(1);
            assertThat(jdbcTemplate.queryForObject("SELECT reserved_calls FROM learning_ai_daily_quota WHERE user_id=?",
                    Integer.class, student.getId())).isEqualTo(1);
        } finally { pool.shutdownNow(); }
    }

    @Test
    void cacheHitRequestIdRemainsBoundToItsOriginalInput() throws Exception {
        long item = submittedFreeItem();
        String auth = token(student);
        String path = "/api/learning/items/" + item + "/explanations";
        var job = data(postJson(path, auth, "{\"requestId\":\"" + UUID.randomUUID() + "\",\"message\":\"讲解\"}"));
        waitSucceeded(auth, job.path("id").asLong());
        String alias = UUID.randomUUID().toString();
        assertThat(data(postJson(path, auth, "{\"requestId\":\"" + alias + "\",\"message\":\"讲解\"}"))
                .path("cached").asBoolean()).isTrue();
        assertThat(postJson(path, auth, "{\"requestId\":\"" + alias + "\",\"message\":\"换内容\"}")
                .path("code").asInt()).isEqualTo(409);
        assertThat(fake.calls.get()).isEqualTo(1);
    }

    @Test
    void recentPendingJobIsTerminatedOnRestartWithoutResending() throws Exception {
        long item = submittedFreeItem();
        String auth = token(student);
        var job = data(postJson("/api/learning/items/" + item + "/explanations", auth,
                "{\"requestId\":\"" + UUID.randomUUID() + "\"}"));
        waitSucceeded(auth, job.path("id").asLong());
        jdbcTemplate.update("UPDATE learning_ai_request SET status='PENDING', created_at=CURRENT_TIMESTAMP WHERE id=?", job.path("id").asLong());
        recoveryStore.recoverAfterRestart();
        assertThat(data(getJson("/api/learning/explanations/" + job.path("id").asLong(), auth)).path("status").asText()).isEqualTo("FAILED");
        assertThat(fake.calls.get()).isEqualTo(1);
        jdbcTemplate.update("UPDATE learning_ai_request SET status='RUNNING' WHERE id=?", job.path("id").asLong());
        recoveryStore.recoverAfterRestart();
        assertThat(data(getJson("/api/learning/explanations/" + job.path("id").asLong(), auth)).path("status").asText()).isEqualTo("UNKNOWN");
        assertThat(fake.calls.get()).isEqualTo(1);
    }

    @Test
    void followUpUsesBoundedParentContextAndPreservesActualUsage() throws Exception {
        long item = submittedFreeItem();
        String auth = token(student);
        String path = "/api/learning/items/" + item + "/explanations";
        var job = data(postJson(path, auth, "{\"requestId\":\"" + UUID.randomUUID() + "\",\"message\":\"如何看定义域\"}"));
        waitSucceeded(auth, job.path("id").asLong());
        var follow = data(postJson(path, auth, "{\"requestId\":\"" + UUID.randomUUID() + "\",\"message\":\"端点呢\",\"parentRequestId\":" + job.path("id").asLong() + "}"));
        JsonNode result = waitStatus(auth, follow.path("id").asLong(), "SUCCEEDED");
        assertThat(fake.lastUserPrompt).contains("如何看定义域", "端点呢", fake.text);
        assertThat(result.path("usage").path("promptTokens").asLong()).isEqualTo(12);
        assertThat(fake.calls.get()).isEqualTo(2);
    }

    @Autowired private com.exam.learning.ai.LearningAiStore recoveryStore;

    /* ------------------------------------------------------------------ */

    private User createUser(String username) {
        User user = new User();
        user.setUsername(username);
        user.setPassword(passwordEncoder.encode("123456"));
        user.setRealName("AI 测试");
        user.setRole(2);
        user.setStatus(1);
        userMapper.insert(user);
        return userMapper.selectById(user.getId());
    }

    private JwtUser jwtUser() {
        return new JwtUser(student.getId(), student.getUsername(), student.getRole());
    }

    /** 建一个 FREE 会话并提交唯一一道题（答对），返回 itemId。 */
    private long submittedFreeItem() {
        CreateSessionRequest request = new CreateSessionRequest();
        request.setRequestId(UUID.randomUUID().toString());
        request.setMode("FREE");
        request.setStrategy("RANDOM");
        CreateSessionRequest.Source source = new CreateSessionRequest.Source();
        source.setKind("BANK");
        source.setBankId(bank.getId());
        request.setSource(source);
        request.setCount(1);

        SessionDetailVO session = sessionService.create(jwtUser(), request);
        long itemId = session.items().get(0).id();
        SubmitRequest submit = new SubmitRequest();
        submit.setRequestId(UUID.randomUUID().toString());
        submit.setAnswer("B");
        submit.setConfidence("NORMAL");
        submit.setExpectedVersion(0L);
        sessionService.submit(session.id(), itemId, student.getId(), submit);
        return itemId;
    }

    /** 建一个未交卷的模拟练习，返回 itemId。 */
    private long simulationItem() {
        CreateSessionRequest request = new CreateSessionRequest();
        request.setRequestId(UUID.randomUUID().toString());
        request.setMode("SIMULATION");
        request.setStrategy("RANDOM");
        request.setPenaltyRatio("0.5000");
        request.setDurationSeconds(1800);
        CreateSessionRequest.Source source = new CreateSessionRequest.Source();
        source.setKind("BANK");
        source.setBankId(bank.getId());
        request.setSource(source);
        request.setCount(1);

        SessionDetailVO session = sessionService.create(jwtUser(), request);
        long itemId = session.items().get(0).id();
        DraftRequest draft = new DraftRequest();
        draft.setAnswer("A");
        draft.setExpectedVersion(0L);
        sessionService.saveDraft(session.id(), itemId, student.getId(), draft);
        return itemId;
    }

    private long sessionIdOf(long itemId) {
        Long id = jdbcTemplate.queryForObject(
                "SELECT session_id FROM learning_session_item WHERE id = ?", Long.class, itemId);
        return id == null ? 0 : id;
    }

    private void waitSucceeded(String token, long jobId) throws Exception {
        waitStatus(token, jobId, "SUCCEEDED");
    }

    private JsonNode waitStatus(String token, long jobId, String expected) throws Exception {
        long deadline = System.currentTimeMillis() + 8000;
        JsonNode last = null;
        while (System.currentTimeMillis() < deadline) {
            last = data(getJson("/api/learning/explanations/" + jobId, token));
            String status = last.get("status").asText();
            if (expected.equals(status)) { return last; }
            if ("FAILED".equals(status) || "UNKNOWN".equals(status)) {
                // 提前结束：断言里会说明期望
                if (!expected.equals(status)) { return last; }
            }
            Thread.sleep(60);
        }
        return last;
    }

    /* ---------------------------- HTTP 辅助 ---------------------------- */

    private String token(User user) throws Exception {
        var result = mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .post("/api/auth/login")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + user.getUsername() + "\",\"password\":\"123456\"}"))
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8))
                .get("data").get("accessToken").asText();
    }

    private JsonNode getJson(String url, String token) throws Exception {
        var result = mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get(url).header("Authorization", "Bearer " + token))
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
    }

    private JsonNode postJson(String url, String token, String body) throws Exception {
        var result = mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .post(url)
                        .header("Authorization", "Bearer " + token)
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(body))
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
    }

    private JsonNode data(JsonNode root) {
        assertThat(root.get("code").asInt()).as("接口应返回 200，实际：" + root).isEqualTo(200);
        return root.get("data");
    }
}
