package com.exam.learning.ai;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 启动收尾：把上次进程留下的任务状态改成「可解释的状态」。
 *
 * <p>进程被杀时，可能留下两类任务：</p>
 * <ul>
 *   <li>RUNNING：请求已经发出去，结果未知 —— 改 UNKNOWN，<b>不重发</b>（可能已经计费）；</li>
 *   <li>PENDING：还在内存队列里没派发，随进程消失 —— 改 FAILED(NOT_DISPATCHED)，
 *       它从未调用供应商、没有费用，用户可以安全地重新发起。</li>
 * </ul>
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "learning.ai.enabled", havingValue = "true")
public class LearningAiRecovery implements ApplicationRunner {

    private final LearningAiStore store;

    public LearningAiRecovery(LearningAiStore store) {
        this.store = store;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            store.recoverAfterRestart();
        } catch (Exception e) {
            log.warn("AI 讲解任务恢复失败（不影响启动）：{}", e.getMessage());
        }
    }
}
