package com.exam.learning;

import com.exam.auth.JwtUser;
import com.exam.common.constant.QuestionType;
import com.exam.entity.Question;
import com.exam.entity.QuestionBank;
import com.exam.entity.User;
import com.exam.learning.application.LearningSessionService;
import com.exam.learning.dto.request.CreateSessionRequest;
import com.exam.learning.dto.request.SubmitRequest;
import com.exam.learning.dto.response.SessionDetailVO;
import com.exam.mapper.QuestionBankMapper;
import com.exam.mapper.QuestionMapper;
import com.exam.mapper.UserMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 真并发下的「双击」语义。
 *
 * <p><b>这个类刻意不加 {@code @Transactional}</b>：事务里的数据对其它线程不可见，
 * 两个线程根本不会真的撞在一起，测出来的「并发」是假的。因此这里自己建数据、
 * 自己清理，并且只断言可确定的结果。</p>
 *
 * <p>要验证的是最贵的一类 bug：重复计分。两个线程同时交卷，如果判分没有幂等保护，
 * 一次 3 分题会变成 6 分。</p>
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DisplayName("个人刷题 · 并发幂等")
class LearningConcurrencyTest {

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
    private QuestionBank bank;
    private Question question;

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        student = new User();
        student.setUsername("cc_" + suffix);
        student.setPassword(passwordEncoder.encode("123456"));
        student.setRealName("并发学生");
        student.setRole(2);
        student.setStatus(1);
        userMapper.insert(student);

        bank = new QuestionBank();
        bank.setName("并发库_" + suffix);
        bank.setSubject("并发");
        bank.setCreatedBy(student.getId());
        bankMapper.insert(bank);

        question = new Question();
        question.setBankId(bank.getId());
        question.setType(QuestionType.SINGLE);
        question.setDifficulty(1);
        question.setContent("并发题");
        question.setOptions("[{\"label\":\"A\",\"content\":\"对\"},{\"label\":\"B\",\"content\":\"错\"}]");
        question.setAnswer("A");
        question.setScore(BigDecimal.valueOf(3));
        question.setStatus(1);
        question.setCreatedBy(student.getId());
        questionMapper.insert(question);
    }

    @AfterEach
    void tearDown() {
        // 本类不参与事务回滚，必须自己收尾；顺序遵循外键：先 item 再 session
        jdbcTemplate.update("DELETE FROM learning_session_item WHERE user_id = ?", student.getId());
        jdbcTemplate.update("DELETE FROM learning_session WHERE user_id = ?", student.getId());
        jdbcTemplate.update("DELETE FROM learning_knowledge_preference WHERE user_id = ?", student.getId());
        jdbcTemplate.update("DELETE FROM question WHERE bank_id = ?", bank.getId());
        jdbcTemplate.update("DELETE FROM question_bank WHERE id = ?", bank.getId());
        jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", student.getId());
    }

    @Test
    @DisplayName("两个线程同时交卷：只结束一次，分数不翻倍")
    void concurrentFinishGradesOnce() throws Exception {
        SessionDetailVO session = createSimulation();
        long sid = session.id();
        sessionService.saveDraft(sid, session.items().get(0).id(), student.getId(), draft("A", 0));

        List<Object> results = runInParallel(
                () -> {
                    sessionService.finish(sid, student.getId());
                    return "ok";
                },
                () -> {
                    sessionService.finish(sid, student.getId());
                    return "ok";
                });

        assertThat(results).hasSize(2);
        SessionDetailVO finished = sessionService.detail(sid, student.getId());
        assertThat(finished.status()).isEqualTo("FINISHED");
        assertThat(finished.knownScore()).as("一次 3 分题不能变成 6 分").isEqualTo("3.00");
        assertThat(finished.items().get(0).signedScore()).isEqualTo("3.00");
    }

    @Test
    @DisplayName("两个线程同时用同一 requestId 提交：都拿到同一结果，只计一次分")
    void concurrentSubmitWithSameRequestIdIsIdempotent() throws Exception {
        SessionDetailVO session = createFree();
        long sid = session.id();
        long iid = session.items().get(0).id();
        String requestId = UUID.randomUUID().toString();

        List<Object> results = runInParallel(
                () -> sessionService.submit(sid, iid, student.getId(), submit(requestId)),
                () -> sessionService.submit(sid, iid, student.getId(), submit(requestId)));

        assertThat(results).hasSize(2);
        SessionDetailVO detail = sessionService.detail(sid, student.getId());
        assertThat(detail.knownScore()).isEqualTo("3.00");
        assertThat(detail.items().get(0).signedScore()).isEqualTo("3.00");
        assertThat(detail.items().get(0).verdict()).isEqualTo("CORRECT");
    }

    @Test
    @DisplayName("两个线程同时创建同一 requestId：只产生一个会话")
    void concurrentCreateWithSameRequestIdProducesOneSession() throws Exception {
        String requestId = UUID.randomUUID().toString();
        List<Object> results = runInParallel(
                () -> sessionService.create(jwtUser(), createRequest(requestId)),
                () -> sessionService.create(jwtUser(), createRequest(requestId)));

        assertThat(results).hasSize(2);
        long first = ((SessionDetailVO) results.get(0)).id();
        long second = ((SessionDetailVO) results.get(1)).id();
        assertThat(second).as("同 requestId 应返回同一个会话").isEqualTo(first);

        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM learning_session WHERE user_id = ?", Integer.class, student.getId());
        assertThat(count).isEqualTo(1);
    }

    // ------------------------------------------------------------------

    private JwtUser jwtUser() {
        return new JwtUser(student.getId(), student.getUsername(), student.getRole());
    }

    private CreateSessionRequest createRequest(String requestId) {
        CreateSessionRequest request = new CreateSessionRequest();
        request.setRequestId(requestId);
        request.setMode("FREE");
        request.setStrategy("RANDOM");
        CreateSessionRequest.Source source = new CreateSessionRequest.Source();
        source.setKind("BANK");
        source.setBankId(bank.getId());
        request.setSource(source);
        request.setCount(1);
        return request;
    }

    private CreateSessionRequest simulationRequest() {
        CreateSessionRequest request = createRequest(UUID.randomUUID().toString());
        request.setMode("SIMULATION");
        request.setPenaltyRatio("0.5000");
        request.setDurationSeconds(1800);
        return request;
    }

    private SessionDetailVO createFree() {
        return sessionService.create(jwtUser(), createRequest(UUID.randomUUID().toString()));
    }

    private SessionDetailVO createSimulation() {
        return sessionService.create(jwtUser(), simulationRequest());
    }

    private com.exam.learning.dto.request.DraftRequest draft(String answer, long version) {
        var request = new com.exam.learning.dto.request.DraftRequest();
        request.setAnswer(answer);
        request.setExpectedVersion(version);
        return request;
    }

    private SubmitRequest submit(String requestId) {
        SubmitRequest request = new SubmitRequest();
        request.setRequestId(requestId);
        request.setAnswer("A");
        request.setConfidence("NORMAL");
        request.setExpectedVersion(0L);
        return request;
    }

    /** 两个任务同时起跑；任一抛异常都会让测试失败（异常会被重新抛出）。 */
    private List<Object> runInParallel(Callable<Object> first, Callable<Object> second) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<Object> a = pool.submit(() -> {
                start.await();
                return first.call();
            });
            Future<Object> b = pool.submit(() -> {
                start.await();
                return second.call();
            });
            start.countDown();
            return List.of(a.get(20, TimeUnit.SECONDS), b.get(20, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
    }
}
