package com.exam.learning.ai;

import com.exam.learning.support.LearningErrors;
import com.exam.learning.support.LearningTime;
import lombok.extern.slf4j.Slf4j;
import com.exam.learning.persistence.LearningAiDailyQuotaMapper;
import com.exam.learning.persistence.LearningAiRequestMapper;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 讲解任务的持久化动作。
 *
 * <p>为什么单独一个 Bean：{@code @Transactional} 靠代理生效，同一个类里自调用会被绕过。
 * 执行链路是「校验（无事务） → 抢占（短事务） → 调外部（绝无事务） → 落库（短事务）」，
 * 每一段都必须是独立的事务边界，所以拆成 Store + Runner 两个 Bean。</p>
 */
@Slf4j
@Service
public class LearningAiStore {

    private final LearningAiRequestMapper requestMapper;
    private final LearningAiDailyQuotaMapper quotaMapper;
    private final LearningAiProperties properties;
    private final LearningTime time;

    public LearningAiStore(LearningAiRequestMapper requestMapper,
                           LearningAiDailyQuotaMapper quotaMapper,
                           LearningAiProperties properties,
                           LearningTime time) {
        this.requestMapper = requestMapper;
        this.quotaMapper = quotaMapper;
        this.properties = properties;
        this.time = time;
    }

    @Transactional
    public void lockForRequest(Long userId) {
        LocalDateTime now = time.now();
        quotaMapper.ensureRow(userId, now.toLocalDate(), now);
        quotaMapper.selectForUpdate(userId, now.toLocalDate());
    }

    /** 额度检查结果。 */
    public record QuotaDecision(boolean allowed, String code, String message) {
        static QuotaDecision ok() {
            return new QuotaDecision(true, null, null);
        }

        static QuotaDecision deny(String code, String message) {
            return new QuotaDecision(false, code, message);
        }
    }

    /**
     * 检查额度并预留一次调用，同时插入 PENDING 任务。
     *
     * <p>锁顺序固定为 <b>quota 行 → item 行</b>（item 行由调用方在校验阶段已锁定或在
     * 本事务内再次确认），避免与其它路径形成环。</p>
     *
     * @return 新任务 ID；额度不足时抛 429
     */
    @Transactional
    public Long createJob(LearningAiRequest job) {
        LocalDateTime now = time.now();
        LocalDate today = now.toLocalDate();

        lockForRequest(job.getUserId());
        LearningAiDailyQuota quota = quotaMapper.selectForUpdate(job.getUserId(), today);
        int used = quota == null || quota.getReservedCalls() == null ? 0 : quota.getReservedCalls();

        if (used >= properties.getDailyCallLimit()) {
            throw LearningErrors.tooManyRequests("AI_DAILY_LIMIT",
                    "今天的 AI 讲解次数已用完（上限 " + properties.getDailyCallLimit() + " 次），明天再试");
        }
        int lastMinute = requestMapper.countCreatedSince(job.getUserId(), now.minusMinutes(1));
        if (lastMinute >= properties.getMinuteCallLimit()) {
            throw LearningErrors.tooManyRequests("AI_RATE_LIMIT",
                    "请求太频繁，请等一分钟再试（每分钟最多 " + properties.getMinuteCallLimit() + " 次）");
        }
        int unfinished = requestMapper.countUnfinished(job.getUserId());
        if (unfinished >= properties.getMaxUnfinishedPerUser()) {
            throw LearningErrors.tooManyRequests("AI_RATE_LIMIT", "上一个讲解还在生成，请稍候");
        }

        quotaMapper.reserveOneCall(job.getUserId(), today, now);
        job.setStatus(LearningAiStatus.PENDING);
        job.setCreatedAt(now);
        job.setUpdatedAt(now);
        requestMapper.insert(job);
        return job.getId();
    }

    /**
     * 预留额度行。并发下两个请求可能同时发现「没有今天的行」，
     * 唯一键会挡住其中一个，捕获后直接复用即可。
     */
    private void ensureQuotaRow(Long userId, LocalDate today, LocalDateTime now) {
        if (quotaMapper.selectOne(userId, today) != null) {
            return;
        }
        LearningAiDailyQuota row = new LearningAiDailyQuota();
        row.setUserId(userId);
        row.setQuotaDate(today);
        row.setReservedCalls(0);
        row.setPromptTokens(0L);
        row.setCompletionTokens(0L);
        row.setUpdatedAt(now);
        try {
            quotaMapper.insert(row);
        } catch (DuplicateKeyException e) {
            log.debug("额度行已被并发创建：userId={}, date={}", userId, today);
        }
    }

    /** CAS PENDING → RUNNING；返回 false 说明别的执行者已经领走了。 */
    @Transactional
    public boolean claim(Long jobId) {
        return requestMapper.markRunning(jobId, time.now()) == 1;
    }

    @Transactional
    public void succeed(Long jobId, Long userId, String text, Long promptTokens, Long completionTokens) {
        LocalDateTime now = time.now();
        LearningAiRequest job = requestMapper.selectByIdAndUser(jobId, userId);
        if (job == null || requestMapper.markSucceeded(jobId, text, promptTokens, completionTokens, now) != 1) {
            return;
        }
        quotaMapper.addUsage(userId, job.getCreatedAt().toLocalDate(),
                promptTokens == null ? 0L : promptTokens,
                completionTokens == null ? 0L : completionTokens,
                now);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void fail(Long jobId, String status, String failureCode) {
        requestMapper.markFailed(jobId, status, failureCode, time.now());
    }

    /** 队列拒绝：没有发出去、没有费用，直接失败并说明原因，不能永久停在 PENDING。 */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void reject(Long jobId) {
        requestMapper.markFailed(jobId, LearningAiStatus.FAILED, "QUEUE_REJECTED", time.now());
    }

    /**
     * 进程启动时的收尾：
     * <ul>
     *   <li>RUNNING → UNKNOWN：请求可能已经发出，结果无法确认，不重发；</li>
     *   <li>本次启动前遗留的 PENDING → FAILED(NOT_DISPATCHED)：队列里的任务随进程消失，
     *       但它从未调用供应商，没有费用，可以安全地让用户重试。</li>
     * </ul>
     */
    @Transactional
    public int recoverAfterRestart() {
        LocalDateTime now = time.now();
        int unknown = requestMapper.markRunningAsUnknown(now);
        int pending = requestMapper.markStalePending(LearningAiStatus.FAILED, "NOT_DISPATCHED",
                now.plusSeconds(1), now);
        if (unknown > 0 || pending > 0) {
            log.warn("AI 讲解任务恢复：RUNNING→UNKNOWN {} 条，PENDING→FAILED {} 条", unknown, pending);
        }
        return unknown + pending;
    }
}
