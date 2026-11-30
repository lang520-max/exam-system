package com.exam.learning.application;

import com.exam.learning.config.LearningProperties;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 过期会话清理。
 *
 * <p>每 30 秒扫一批「已过截止时间但仍 ACTIVE」的会话，逐个在自己的短事务里结束。
 * 前端倒计时只是显示，用户完全可以直接关掉页面 —— 没有服务端兜底，
 * 那一轮会永远停在 ACTIVE，既不出分，也不进入统计。</p>
 *
 * <p><b>为什么自己起一个调度线程，而不用 {@code @Scheduled}</b>：
 * {@code @Scheduled} 依赖容器里的 {@code @EnableScheduling}，而本项目的那个开关
 * 属于旧考试的 {@code app.exam.scheduling-enabled}。如果学习模块复用它，
 * 就会出现两个方向相反的坑：</p>
 * <ul>
 *   <li>只开学习、关掉考试清理 → 学习会话永远不过期结束；</li>
 *   <li>为了开学习而补一个 {@code @EnableScheduling} → 把旧考试的超时清理、
 *       待判分补偿一起打开，等于偷偷改了正式考试的行为。</li>
 * </ul>
 * <p>用自己的单线程调度器，两个开关彻底解耦：学习开不开，考试任务都不受影响。</p>
 */
@Slf4j
@Component
@ConditionalOnProperty(name = {"learning.enabled", "learning.scheduling-enabled"}, havingValue = "true")
public class LearningExpiryJob {

    private final LearningSessionReader reader;
    private final LearningSessionWriter writer;
    private final LearningProperties properties;

    private ScheduledExecutorService executor;

    public LearningExpiryJob(LearningSessionReader reader,
                             LearningSessionWriter writer,
                             LearningProperties properties) {
        this.reader = reader;
        this.writer = writer;
        this.properties = properties;
    }

    @PostConstruct
    void start() {
        long interval = Math.max(1000L, properties.getExpireSweepIntervalMs());
        ThreadFactory factory = new ThreadFactory() {
            private final AtomicInteger seq = new AtomicInteger();

            @Override
            public Thread newThread(Runnable runnable) {
                Thread thread = new Thread(runnable, "learning-expiry-" + seq.incrementAndGet());
                // 守护线程：应用关闭时不阻塞 JVM 退出
                thread.setDaemon(true);
                return thread;
            }
        };
        executor = Executors.newSingleThreadScheduledExecutor(factory);
        executor.scheduleWithFixedDelay(this::sweepQuietly, interval, interval, TimeUnit.MILLISECONDS);
        log.info("学习会话过期扫描已启动，间隔 {} ms", interval);
    }

    @PreDestroy
    void stop() {
        if (executor != null) {
            executor.shutdownNow();
        }
    }

    private void sweepQuietly() {
        try {
            sweepNow();
        } catch (Exception e) {
            // 调度线程里抛异常会让后续执行直接停止，必须吞掉并记录
            log.warn("学习会话过期扫描异常：{}", e.getMessage());
        }
    }

    /**
     * 立即扫一批（测试与运维手动触发用）。
     *
     * @return 本次实际处理的会话数
     */
    public int sweepNow() {
        List<Long> ids;
        try {
            ids = reader.findExpiredIds(properties.getExpireBatchSize());
        } catch (Exception e) {
            log.warn("学习会话过期扫描失败：{}", e.getMessage());
            return 0;
        }
        int handled = 0;
        for (Long id : ids) {
            try {
                writer.closeExpiredById(id);
                handled++;
            } catch (Exception e) {
                // 单条失败不阻断整批：下个周期还会再扫到它
                log.warn("结束过期学习会话失败：sessionId={}, reason={}", id, e.getMessage());
            }
        }
        if (handled > 0) {
            log.info("已结束 {} 个过期学习会话", handled);
        }
        return handled;
    }
}
