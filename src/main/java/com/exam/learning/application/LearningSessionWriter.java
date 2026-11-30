package com.exam.learning.application;

import com.exam.auth.JwtUser;
import com.exam.learning.config.LearningProperties;
import com.exam.learning.domain.PracticeScorePolicy;
import com.exam.learning.dto.request.ConfidenceRequest;
import com.exam.learning.dto.request.CreateSessionRequest;
import com.exam.learning.dto.request.DraftRequest;
import com.exam.learning.dto.request.SelfGradeRequest;
import com.exam.learning.dto.request.SubmitRequest;
import com.exam.learning.persistence.LearningSessionItemMapper;
import com.exam.learning.persistence.LearningSessionMapper;
import com.exam.learning.persistence.entity.LearningSession;
import com.exam.learning.persistence.entity.LearningSessionItem;
import com.exam.learning.persistence.row.AggregateRow;
import com.exam.learning.support.LearningErrors;
import com.exam.learning.support.LearningSnapshot;
import com.exam.learning.support.LearningTime;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 学习会话的写路径（创建、暂存、提交、信心标记、自评、结束、放弃）。
 *
 * <p><b>为什么所有方法都带 {@code @Transactional}，并且都先锁会话行</b>：
 * 「交卷」与「暂存」可能同时到达。若先锁题目再锁会话，两个方向相反的请求会互相等待；
 * 统一成 session → item 的固定顺序，就只剩下等待、不会成环。</p>
 *
 * <p><b>为什么结束要单独放在这里而不是 facade</b>：facade 调用本类的方法，
 * 走的是 Spring 代理，事务才会真正生效；写在同一个类里自调用，注解会被绕过。</p>
 */
@Slf4j
@Service
public class LearningSessionWriter {

    private static final BigDecimal ZERO = new BigDecimal("0.00");

    private final LearningSessionMapper sessionMapper;
    private final LearningSessionItemMapper itemMapper;
    private final com.exam.mapper.QuestionBankMapper bankMapper;
    private final LearningCreateNormalizer normalizer;
    private final LearningQuestionSelector selector;
    private final LearningItemGrader grader;
    private final LearningScoreService scoreService;
    private final LearningProperties properties;
    private final LearningTime time;

    public LearningSessionWriter(LearningSessionMapper sessionMapper,
                                 LearningSessionItemMapper itemMapper,
                                 com.exam.mapper.QuestionBankMapper bankMapper,
                                 LearningCreateNormalizer normalizer,
                                 LearningQuestionSelector selector,
                                 LearningItemGrader grader,
                                 LearningScoreService scoreService,
                                 LearningProperties properties,
                                 LearningTime time) {
        this.sessionMapper = sessionMapper;
        this.itemMapper = itemMapper;
        this.bankMapper = bankMapper;
        this.normalizer = normalizer;
        this.selector = selector;
        this.grader = grader;
        this.scoreService = scoreService;
        this.properties = properties;
        this.time = time;
    }

    /** 写操作的结果：会话最新状态 + 本题最新状态。 */
    public record ItemMutation(LearningSession session, LearningSessionItem item) {
    }

    // ------------------------------------------------------------------
    //  创建
    // ------------------------------------------------------------------

    /**
     * 创建会话；同 requestId 同内容返回原会话，同 requestId 不同内容 409。
     *
     * <p>事务内一次性写入会话与全部快照：中途任何一道题写失败，整轮回滚 ——
     * 不会留下「会话有 10 道题、实际只有 3 个快照」这种半成品。</p>
     */
    @Transactional
    public Long create(JwtUser user, CreateSessionRequest request) {
        LearningCreateCommand command = normalizer.normalize(request);
        Long userId = user.getId();

        LearningSession existing = sessionMapper.selectByRequestId(userId, command.requestId());
        if (existing != null) {
            return sameRequestOrConflict(existing, command);
        }

        LocalDateTime now = time.now();
        LearningQuestionSelector.Selection selection = selector.select(user, command, now);
        if (selection.items().isEmpty()) {
            throw LearningErrors.conflict("POOL_EMPTY", "没有符合条件的可练习题，请放宽筛选或换一个题库");
        }

        LearningSession session = new LearningSession();
        session.setUserId(userId);
        session.setBankId(selection.bankId());
        session.setMode(command.mode());
        session.setStrategy(command.strategy());
        session.setStatus(LearningSession.STATUS_ACTIVE);
        session.setCreateRequestId(command.requestId());
        session.setCreatePayloadHash(command.payloadHash());
        session.setPenaltyRatio(command.penaltyRatio());
        session.setScoreRuleVersion(PracticeScorePolicy.VERSION);
        session.setRecommendationRuleVersion(
                "DAILY".equals(command.strategy()) ? com.exam.learning.domain.SpacedReviewPolicy.VERSION
                        : com.exam.learning.domain.PracticeRecommendationPolicy.VERSION);
        session.setFilterJson(command.filterJson());
        // 完整卷的 requestedCount 就是实际题数：用户没有「我要 10 道」的意图可比较
        int requested = selection.requestedCount()!=null ? selection.requestedCount()
                : command.paper() ? selection.items().size() : command.count();
        session.setRequestedCount(requested);
        session.setActualCount(selection.items().size());
        session.setFullScore(sum(selection.items()));
        session.setKnownScore(ZERO);
        session.setPendingCount(0);
        session.setScoreFinalized(false);
        session.setDurationSeconds(command.durationSeconds());
        session.setStartedAt(now);
        session.setDeadlineAt(command.durationSeconds() == null ? null : now.plusSeconds(command.durationSeconds()));
        session.setUpdatedAt(now);
        session.setVersion(0L);

        try {
            sessionMapper.insert(session);
        } catch (DuplicateKeyException e) {
            // 并发的双击创建：唯一键挡住了第二次插入，回读第一次的结果返回
            LearningSession concurrent = sessionMapper.selectByRequestId(userId, command.requestId());
            if (concurrent == null) {
                throw e;
            }
            return sameRequestOrConflict(concurrent, command);
        }

        int position = 1;
        // 一轮练习的题都来自同一个题库，科目查一次即可（快照里要记科目名而不是 id）
        String subject = subjectOf(session.getBankId());
        for (LearningQuestionSelector.Selected selected : selection.items()) {
            insertItem(session, selected, position++, now, subject);
        }
        return session.getId();
    }

    private Long sameRequestOrConflict(LearningSession existing, LearningCreateCommand command) {
        if (!command.payloadHash().equals(existing.getCreatePayloadHash())) {
            throw LearningErrors.conflict("IDEMPOTENCY_CONFLICT",
                    "相同 requestId 的请求内容不一致，请换一个 requestId");
        }
        return existing.getId();
    }

    private void insertItem(LearningSession session, LearningQuestionSelector.Selected selected,
                            int position, LocalDateTime now, String subject) {
        LearningSnapshot snapshot = LearningSnapshot.from(selected.question(), subject, selected.fullScore());
        LearningSessionItem item = new LearningSessionItem();
        item.setSessionId(session.getId());
        item.setUserId(session.getUserId());
        item.setPositionNo(position);
        item.setQuestionId(snapshot.questionId());
        item.setBankId(snapshot.bankId());
        item.setCategory(snapshot.category());
        item.setQuestionType(snapshot.type());
        item.setDifficulty(snapshot.difficulty());
        item.setSnapshotJson(snapshot.snapshotJson());
        item.setSnapshotHash(snapshot.snapshotHash());
        item.setQuestionVersionHash(snapshot.questionVersionHash());
        item.setFullScore(selected.fullScore());
        item.setRecommendationReason(selected.reason());
        item.setConfidence("NORMAL");
        item.setUpdatedAt(now);
        item.setVersion(0L);
        itemMapper.insert(item);
    }

    /**
     * 快照里的科目来自题库（bank.subject），不是题目的。
     * 题库被删时留空，不影响本轮练习。
     */
    private String subjectOf(Long bankId) {
        if (bankId == null) {
            return null;
        }
        com.exam.entity.QuestionBank bank = bankMapper.selectById(bankId);
        return bank == null ? null : bank.getSubject();
    }

    // ------------------------------------------------------------------
    //  暂存 / 提交 / 信心标记
    // ------------------------------------------------------------------

    @Transactional
    public ItemMutation saveDraft(Long sessionId, Long itemId, Long userId, DraftRequest request) {
        String answer = validateAnswer(request == null ? null : request.getAnswer());
        long expectedVersion = requireVersion(request == null ? null : request.getExpectedVersion());
        LearningSession session = requireActiveSession(sessionId, userId);
        LearningSessionItem item = requireItem(itemId, sessionId, userId, true);
        if (item.submitted()) {
            throw LearningErrors.conflict("ALREADY_SUBMITTED", "本题已提交，不能再修改草稿");
        }
        int rows = itemMapper.updateDraft(itemId, sessionId, userId, answer, expectedVersion, time.now());
        if (rows == 0) {
            throw LearningErrors.conflict("VERSION_CONFLICT", "数据已更新，请刷新后重试");
        }
        return new ItemMutation(session, itemMapper.selectByIdInSession(itemId, sessionId, userId));
    }

    /**
     * 自由练题逐题提交。
     *
     * <p><b>顺序是刻意的</b>：先核验归属与「是不是同一请求的重试」，再判断会话状态与版本。</p>
     * <ul>
     *   <li>重试判定必须在版本检查之前：前端拿到响应后网络超时重试时，item 的 version 已经 +1，
     *       合法重试会被判成版本冲突 —— 这正是用户最常遇到的「我明明只提交了一次」；</li>
     *   <li>重试判定也必须在状态检查之前：提交成功→交卷→前端重放同一请求，契约要求 200 返回原结果。
     *       但这条捷径只对「同 requestId + 同内容」开放，新请求在已结束的会话上仍然被拒，
     *       不会因为幂等而重新判分。</li>
     * </ul>
     */
    @Transactional
    public ItemMutation submit(Long sessionId, Long itemId, Long userId, SubmitRequest request) {
        if (request == null) {
            throw LearningErrors.badRequest("VALIDATION", "请求体不能为空");
        }
        String requestId = requireRequestId(request.getRequestId());
        String answer = validateAnswer(request.getAnswer());
        String confidence = parseConfidence(request.getConfidence());

        // 归属校验：会话与题目都必须属于当前用户，且题目属于 URL 里的会话
        LearningSession session = requireSessionForUpdate(sessionId, userId);
        LearningSessionItem item = requireItem(itemId, sessionId, userId, true);

        String payloadHash = grader.payloadHash(request.getAnswer(), confidence);
        if (item.getSubmissionRequestId() != null) {
            if (!item.getSubmissionRequestId().equals(requestId)) {
                throw LearningErrors.conflict("ALREADY_SUBMITTED", "本题已提交，不能修改答案");
            }
            if (!payloadHash.equals(item.getSubmissionPayloadHash())) {
                throw LearningErrors.conflict("IDEMPOTENCY_CONFLICT", "相同 requestId 的提交内容不一致");
            }
            // 合法重放：无论会话是 ACTIVE / FINISHED / ABANDONED，都只读返回原结果
            return new ItemMutation(session, item);
        }

        if (!session.active()) {
            throw LearningErrors.conflict("SESSION_NOT_ACTIVE", "会话已结束或已放弃，不能继续作答");
        }
        if (due(session, time.now())) {
            throw LearningErrors.conflict("SESSION_EXPIRED", "已到截止时间，不能再修改作答");
        }
        if (session.simulation()) {
            throw LearningErrors.conflict("MODE_NOT_ALLOWED", "模拟练习只暂存作答，请整卷交卷后查看结果");
        }
        long expectedVersion = requireVersion(request.getExpectedVersion());

        LocalDateTime now = time.now();
        LearningSnapshot snapshot = LearningSnapshot.parse(item.getSnapshotJson());
        LearningItemGrader.Result result = grader.grade(
                PracticeScorePolicy.Mode.FREE, session.getPenaltyRatio(), snapshot, answer);

        int rows = itemMapper.updateSubmission(itemId, sessionId, userId, answer, requestId, payloadHash,
                confidence, result.verdict().name(), result.gradingSource(),
                result.awardedScore(), result.signedScore(), now,
                result.pending() ? null : now, expectedVersion, now);
        if (rows == 0) {
            // 并发双击提交：另一条请求刚刚写进去。若它写的是同一个请求，这里回读原结果，
            // 而不是报版本冲突 —— 用户点了一次，不该看到「数据已更新，请刷新」。
            LearningSessionItem current = itemMapper.selectByIdInSession(itemId, sessionId, userId);
            if (current != null && requestId.equals(current.getSubmissionRequestId())
                    && payloadHash.equals(current.getSubmissionPayloadHash())) {
                refreshAggregate(session);
                return new ItemMutation(session, current);
            }
            throw LearningErrors.conflict("VERSION_CONFLICT", "数据已更新，请刷新后重试");
        }
        LearningSessionItem updated = itemMapper.selectByIdInSession(itemId, sessionId, userId);
        refreshAggregate(session);
        return new ItemMutation(session, updated);
    }

    /**
     * 信心标记（蒙对 / 没把握 / 未标记）。
     *
     * <p>自由练题的已提交题在<b>任何状态</b>下都能补标：练习结束后复盘时才发现「这题其实是蒙的」
     * 是最常见的场景，如果只在 ACTIVE 允许，这个信号就永远补不上。
     * 补标只改 confidence，不动答案、提交时间、提交次数与分数。</p>
     *
     * <p>模拟练习不提供这个接口（02 契约只给 FREE），未提交题与越权仍是拒绝。</p>
     */
    @Transactional
    public ItemMutation setConfidence(Long sessionId, Long itemId, Long userId, ConfidenceRequest request) {
        String confidence = parseConfidence(request == null ? null : request.getConfidence());
        long expectedVersion = requireVersion(request == null ? null : request.getExpectedVersion());
        LearningSession session = requireSessionForUpdate(sessionId, userId);
        if (session.simulation()) {
            throw LearningErrors.conflict("MODE_NOT_ALLOWED", "模拟练习不提供信心标记");
        }
        LearningSessionItem item = requireItem(itemId, sessionId, userId, true);
        if (!item.submitted()) {
            throw LearningErrors.conflict("NOT_SUBMITTED", "请先提交作答，再标记是否蒙对");
        }
        int rows = itemMapper.updateConfidence(itemId, sessionId, userId, confidence, expectedVersion, time.now());
        if (rows == 0) {
            throw LearningErrors.conflict("VERSION_CONFLICT", "数据已更新，请刷新后重试");
        }
        return new ItemMutation(session, itemMapper.selectByIdInSession(itemId, sessionId, userId));
    }

    // ------------------------------------------------------------------
    //  主观题自评
    // ------------------------------------------------------------------

    @Transactional
    public ItemMutation selfGrade(Long sessionId, Long itemId, Long userId, SelfGradeRequest request) {
        if (request == null) {
            throw LearningErrors.badRequest("VALIDATION", "请求体不能为空");
        }
        long expectedVersion = requireVersion(request.getExpectedVersion());
        LearningSession session = requireSessionForUpdate(sessionId, userId);
        if (session.simulation() && !session.finished()) {
            throw LearningErrors.conflict("SESSION_NOT_FINISHED", "模拟练习交卷后才能自评");
        }
        // 自由练题即使放弃，已提交的题仍可自评：答案当时已经展示过，
        // 自评只是给这道题一个结论，不改变作答记录，也不复活这一轮练习。
        LearningSessionItem item = requireItem(itemId, sessionId, userId, true);
        if (!item.submitted()) {
            throw LearningErrors.conflict("NOT_SUBMITTED", "本题尚未提交，不能自评");
        }
        int type = item.getQuestionType() == null ? 0 : item.getQuestionType();
        if (type < 3) {
            throw LearningErrors.badRequest("VALIDATION", "客观题由系统判分，不需要自评");
        }
        if (item.getSubmittedAnswer() == null || item.getSubmittedAnswer().isBlank()) {
            throw LearningErrors.badRequest("VALIDATION", "空白作答记为 0 分，不需要自评");
        }

        LearningSnapshot snapshot = LearningSnapshot.parse(item.getSnapshotJson());
        BigDecimal awarded = scoreService.parseAwardedScore(request.getAwardedScore(), snapshot.fullScore());
        PracticeScorePolicy.Mode mode = session.simulation()
                ? PracticeScorePolicy.Mode.SIMULATION : PracticeScorePolicy.Mode.FREE;
        LearningItemGrader.Result result = grader.selfGrade(mode, session.getPenaltyRatio(), snapshot, awarded);

        LocalDateTime now = time.now();
        int rows = itemMapper.updateSelfGrade(itemId, sessionId, userId, result.verdict().name(),
                result.awardedScore(), result.signedScore(), now, expectedVersion, now);
        if (rows == 0) {
            throw LearningErrors.conflict("VERSION_CONFLICT", "数据已更新，请刷新后重试");
        }
        LearningSessionItem updated = itemMapper.selectByIdInSession(itemId, sessionId, userId);
        // 重新聚合而不是「上次总分 + 本次」：重复自评不会把分越叠越高
        refreshAggregate(session);
        return new ItemMutation(session, updated);
    }

    // ------------------------------------------------------------------
    //  结束 / 放弃 / 超时
    // ------------------------------------------------------------------

    /** 结束会话；已结束返回原结果（幂等），已放弃则拒绝。 */
    @Transactional
    public void finish(Long sessionId, Long userId) {
        LearningSession session = requireSessionForUpdate(sessionId, userId);
        if (session.finished()) {
            return;
        }
        if (!session.active()) {
            throw LearningErrors.conflict("SESSION_NOT_ACTIVE", "会话已放弃，不能结束");
        }
        doFinish(session);
    }

    /** 到期则结束；未到期或已结束都不做任何事。 */
    @Transactional
    public void closeIfExpired(Long sessionId, Long userId) {
        LearningSession session = sessionMapper.selectForUpdate(sessionId, userId);
        if (session == null || !session.active() || !due(session, time.now())) {
            return;
        }
        doFinish(session);
    }

    /**
     * 定时任务入口：按 id 处理。
     *
     * <p>先读一次拿到 userId，再用「id + userId」去锁 —— 锁条件里始终带所有者，
     * 不因为「是系统任务」就放宽成只按 id 更新。</p>
     */
    @Transactional
    public void closeExpiredById(Long sessionId) {
        LearningSession probe = sessionMapper.selectById(sessionId);
        if (probe == null) {
            return;
        }
        LearningSession session = sessionMapper.selectForUpdate(probe.getId(), probe.getUserId());
        if (session == null || !session.active() || !due(session, time.now())) {
            return;
        }
        doFinish(session);
    }

    @Transactional
    public void abandon(Long sessionId, Long userId) {
        LearningSession session = requireSessionForUpdate(sessionId, userId);
        if (LearningSession.STATUS_ABANDONED.equals(session.getStatus())) {
            return;
        }
        if (session.finished()) {
            throw LearningErrors.conflict("SESSION_NOT_ACTIVE", "会话已结束，不能放弃");
        }
        int rows = sessionMapper.markAbandoned(sessionId, userId, time.now());
        if (rows == 0) {
            throw LearningErrors.conflict("SESSION_NOT_ACTIVE", "会话状态已变化，请刷新");
        }
        // 放弃不判分、不产生证据：已提交的自由练题保留原结果，模拟练习则整轮不算数
    }

    /**
     * 真正结束一轮：模拟练习先把最新草稿转成提交并判分，再汇总。
     *
     * <p>「用数据库里的最新草稿」而不是请求体里的答案：前端可能在最后一次暂存
     * 还没落库时就点了交卷，接收请求体里的答案会让交卷结果和草稿不一致，
     * 而学生以为自己答的是最后一版。</p>
     */
    private void doFinish(LearningSession session) {
        LocalDateTime now = time.now();
        List<LearningSessionItem> items = itemMapper.lockBySession(session.getId(), session.getUserId());
        if (session.simulation()) {
            for (LearningSessionItem item : items) {
                if (item.submitted()) {
                    continue;
                }
                LearningSnapshot snapshot = LearningSnapshot.parse(item.getSnapshotJson());
                LearningItemGrader.Result result = grader.grade(
                        PracticeScorePolicy.Mode.SIMULATION, session.getPenaltyRatio(),
                        snapshot, item.getDraftAnswer());
                int rows = itemMapper.updateSubmissionOnFinish(item.getId(), session.getId(), session.getUserId(),
                        item.getDraftAnswer(), result.verdict().name(), result.gradingSource(),
                        result.awardedScore(), result.signedScore(), now,
                        result.pending() ? null : now, item.getVersion(), now);
                if (rows == 0) {
                    throw LearningErrors.conflict("VERSION_CONFLICT", "会话内容正在被修改，请重试交卷");
                }
                item.setSubmittedAt(now);
                item.setVerdict(result.verdict().name());
                item.setGradingSource(result.gradingSource());
                item.setAwardedScore(result.awardedScore());
                item.setSignedScore(result.signedScore());
            }
        }

        PracticeScorePolicy.Total total = scoreService.total(items);
        boolean finalized = total.pendingCount() == 0;
        int rows = sessionMapper.markFinished(session.getId(), session.getUserId(), now,
                total.knownScore(), total.pendingCount(), finalized, now);
        if (rows == 0) {
            // 另一个事务已经结束了这一轮（并发交卷/定时任务），本次无需再做任何事
            log.info("会话已被其他请求结束：sessionId={}", session.getId());
            return;
        }
        session.setStatus(LearningSession.STATUS_FINISHED);
        session.setFinishedAt(now);
        session.setKnownScore(total.knownScore());
        session.setPendingCount(total.pendingCount());
        session.setScoreFinalized(finalized);
    }

    // ------------------------------------------------------------------
    //  内部工具
    // ------------------------------------------------------------------

    private void refreshAggregate(LearningSession session) {
        AggregateRow aggregate = itemMapper.aggregate(session.getId());
        BigDecimal known = aggregate == null || aggregate.getKnownScore() == null
                ? ZERO : aggregate.getKnownScore().setScale(2, RoundingMode.HALF_UP);
        int pending = aggregate == null || aggregate.getPendingCount() == null
                ? 0 : aggregate.getPendingCount();
        boolean finalized = session.finished() && pending == 0;
        sessionMapper.updateAggregate(session.getId(), session.getUserId(), known, pending, finalized, time.now());
        session.setKnownScore(known);
        session.setPendingCount(pending);
        session.setScoreFinalized(finalized);
    }

    private LearningSession requireActiveSession(Long sessionId, Long userId) {
        LearningSession session = requireSessionForUpdate(sessionId, userId);
        if (!session.active()) {
            throw LearningErrors.conflict("SESSION_NOT_ACTIVE", "会话已结束或已放弃，不能继续作答");
        }
        if (due(session, time.now())) {
            throw LearningErrors.conflict("SESSION_EXPIRED", "已到截止时间，不能再修改作答");
        }
        return session;
    }

    private LearningSession requireSessionForUpdate(Long sessionId, Long userId) {
        LearningSession session = sessionMapper.selectForUpdate(sessionId, userId);
        if (session == null) {
            throw LearningErrors.notFound("练习会话不存在");
        }
        return session;
    }

    private LearningSessionItem requireItem(Long itemId, Long sessionId, Long userId, boolean lock) {
        LearningSessionItem item = lock
                ? itemMapper.selectForUpdate(itemId, sessionId, userId)
                : itemMapper.selectByIdInSession(itemId, sessionId, userId);
        if (item == null) {
            throw LearningErrors.notFound("题目不存在或不属于该练习");
        }
        return item;
    }

    private boolean due(LearningSession session, LocalDateTime now) {
        return session.getDeadlineAt() != null && !session.getDeadlineAt().isAfter(now);
    }

    private BigDecimal sum(List<LearningQuestionSelector.Selected> items) {
        BigDecimal total = ZERO;
        for (LearningQuestionSelector.Selected item : items) {
            total = total.add(item.fullScore());
        }
        return total.setScale(2, RoundingMode.UNNECESSARY);
    }

    private String validateAnswer(String answer) {
        if (answer != null && answer.length() > properties.getMaxAnswerChars()) {
            throw LearningErrors.tooLarge("作答内容超过 " + properties.getMaxAnswerChars() + " 个字符");
        }
        return answer;
    }

    private String parseConfidence(String raw) {
        if (raw == null || raw.isBlank()) {
            return "NORMAL";
        }
        String value = raw.trim().toUpperCase(java.util.Locale.ROOT);
        if (!"NORMAL".equals(value) && !"UNSURE".equals(value) && !"GUESSED".equals(value)) {
            throw LearningErrors.badRequest("VALIDATION", "confidence 只能是 NORMAL / UNSURE / GUESSED");
        }
        return value;
    }

    /**
     * 写接口必须带乐观锁版本。
     *
     * <p>缺失版本曾经被当作「不校验」放行，结果两个标签页同时编辑时，
     * 后到的请求会静默覆盖先到的内容 —— 用户看到的是「我写的答案自己变了」。
     * 现在缺失或负数直接 400：宁可让前端补一个 version，也不接受无保护的覆盖。</p>
     */
    private long requireVersion(Long expectedVersion) {
        if (expectedVersion == null || expectedVersion < 0) {
            throw LearningErrors.badRequest("VALIDATION", "缺少 expectedVersion（请带上题目当前的 version）");
        }
        return expectedVersion;
    }

    private String requireRequestId(String raw) {
        String value = raw == null ? null : raw.trim();
        if (value == null || value.isEmpty()) {
            throw LearningErrors.badRequest("VALIDATION", "requestId 不能为空");
        }
        if (value.length() > 36) {
            throw LearningErrors.badRequest("VALIDATION", "requestId 最长 36 个字符");
        }
        return value;
    }
}
