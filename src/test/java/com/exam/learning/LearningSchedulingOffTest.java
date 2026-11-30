package com.exam.learning;

import com.exam.learning.application.LearningExpiryJob;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 学习接口开、过期任务关：接口照常可用，只是没有后台扫描。
 *
 * <p>与 {@link LearningExpiryJobTest} 一起覆盖两组开关组合：</p>
 * <ul>
 *   <li>本类：{@code learning.scheduling-enabled=false} → 任务 Bean 不存在，接口仍可用；</li>
 *   <li>那个类：{@code =true} 且旧考试调度关闭 → 任务存在且能结束过期会话。</li>
 * </ul>
 */
@SpringBootTest(properties = {"learning.scheduling-enabled=false"})
@ActiveProfiles("test")
@DisplayName("个人刷题 · 定时开关")
class LearningSchedulingOffTest {

    @Autowired
    private ApplicationContext context;

    @Test
    @DisplayName("关掉调度后不注册过期任务，但学习接口仍然可用")
    void jobIsAbsentWhenSchedulingDisabled() {
        assertThat(context.getBeanNamesForType(LearningExpiryJob.class))
                .as("learning.scheduling-enabled=false 时不应注册过期任务").isEmpty();
        // 学习控制器与写服务仍然存在（否则接口会 404，用户无法使用非 AI 功能）
        assertThat(context.getBean(com.exam.learning.controller.LearningSessionController.class)).isNotNull();
        assertThat(context.getBean(com.exam.learning.controller.LearningCatalogController.class)).isNotNull();
    }
}
