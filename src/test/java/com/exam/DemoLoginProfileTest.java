package com.exam;

import com.exam.controller.DemoLoginController;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class DemoLoginProfileTest {
    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withUserConfiguration(DemoLoginController.class);

    @Test
    void exposesShortcutsOnlyInDemoEnvironments() {
        context.run(app -> assertThat(app).doesNotHaveBean(DemoLoginController.class));
        context.withPropertyValues("spring.profiles.active=dev")
                .run(app -> assertThat(app).hasSingleBean(DemoLoginController.class));
        context.withPropertyValues("spring.profiles.active=demo")
                .run(app -> assertThat(app).hasSingleBean(DemoLoginController.class));
        context.withPropertyValues("spring.profiles.active=prod,dev")
                .run(app -> assertThat(app).doesNotHaveBean(DemoLoginController.class));
    }
}
