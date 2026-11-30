package com.exam.learning.ai;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 讲解任务执行器。
 *
 * <p>边界很小也很硬：全局 2 个线程、队列 20，满了直接拒绝（任务立即置 FAILED/QUEUE_REJECTED），
 * 不无限堆积。理由是按量计费的外部调用，排长队只会让用户等到超时、还照样付钱。</p>
 *
 * <p><b>HTTP 调用绝不持有数据库事务</b>：执行体里先做一次 CAS（PENDING→RUNNING）确认
 * 「由我来发」，再在事务之外调用供应商，最后用另一个短事务落库。</p>
 */
@Slf4j
@Service
@ConditionalOnProperty(name = "learning.ai.enabled", havingValue = "true")
public class LearningAiRunner {

    private final LearningAiStore store;
    private final ObjectProvider<LearningAiClient> clientProvider;
    private final ThreadPoolExecutor executor;

    public LearningAiRunner(LearningAiStore store,
                            ObjectProvider<LearningAiClient> clientProvider,
                            LearningAiProperties properties) {
        this.store = store;
        this.clientProvider = clientProvider;
        this.executor = new ThreadPoolExecutor(
                Math.max(1, properties.getWorkerThreads()),
                Math.max(1, properties.getWorkerThreads()),
                60, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(Math.max(1, properties.getQueueCapacity())),
                threadFactory(),
                new ThreadPoolExecutor.AbortPolicy());
        this.executor.allowCoreThreadTimeOut(true);
    }

    private static ThreadFactory threadFactory() {
        AtomicInteger seq = new AtomicInteger();
        return runnable -> {
            Thread thread = new Thread(runnable, "learning-ai-" + seq.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }

    /**
     * 提交一个任务。
     *
     * @return false 表示队列已满（调用方负责把任务置为失败，不能留在 PENDING）
     */
    public boolean submit(Long jobId, Long userId, LearningAiClient.Prompt prompt) {
        try {
            executor.execute(() -> run(jobId, userId, prompt));
            return true;
        } catch (RejectedExecutionException e) {
            log.warn("AI 讲解队列已满，任务直接失败：jobId={}", jobId);
            return false;
        }
    }

    private void run(Long jobId, Long userId, LearningAiClient.Prompt prompt) {
        // ① 抢占：只有把 PENDING 改成 RUNNING 的那个线程才发请求
        if (!store.claim(jobId)) {
            log.debug("讲解任务已被其它执行者领取：jobId={}", jobId);
            return;
        }
        LearningAiClient client = clientProvider.getIfAvailable();
        if (client == null) {
            store.fail(jobId, LearningAiStatus.FAILED, "AI_UNAVAILABLE");
            return;
        }
        try {
            // ② 事务之外调用（这是整条链路唯一慢的地方）
            LearningAiClient.Completion completion = client.complete(prompt);
            store.succeed(jobId, userId, completion.text(),
                    completion.promptTokens(), completion.completionTokens());
        } catch (LearningAiClient.LearningAiException e) {
            // ③ 分类落库：可能已计费的记 UNKNOWN，明确拒绝的记 FAILED；都不自动重试
            String status = e.uncertain() ? LearningAiStatus.UNKNOWN : LearningAiStatus.FAILED;
            log.warn("AI 讲解失败：jobId={}, code={}, uncertain={}", jobId, e.code(), e.uncertain());
            store.fail(jobId, status, e.code());
        } catch (RuntimeException e) {
            log.warn("AI 讲解异常：jobId={}, reason={}", jobId, e.getMessage());
            store.fail(jobId, LearningAiStatus.UNKNOWN, "UNEXPECTED");
        }
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }
}
