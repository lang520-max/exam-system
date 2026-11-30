package com.exam.learning.ai;

import lombok.Data;
import lombok.ToString;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Max;
import org.springframework.validation.annotation.Validated;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 单题 AI 讲解的独立配置。
 *
 * <p>与旧考试的 {@code app.ai.*}（自动批卷）完全分开：打开讲解不能顺带打开自动批卷，
 * 反之亦然。密钥只从环境变量读，绝不写进仓库、页面或日志。</p>
 *
 * <p>限额默认值来自任务书：每人每天 20 次新调用、每分钟 3 次、同人最多 1 个未完成任务，
 * 全局 2 个工作线程 + 20 的队列，单次 HTTP 25 秒、输出上限 256 tokens。</p>
 */
@Data
@Validated
@Component
@ConfigurationProperties(prefix = "learning.ai")
public class LearningAiProperties {

    /** 总开关，默认关闭；未开启时讲解接口返回 503，其余学习功能不受影响 */
    private boolean enabled = false;

    /** OpenAI 兼容的 base url（如 https://api.deepseek.com/v1），代码会拼 /chat/completions */
    private String baseUrl = "";

    private String model = "";

    /** 只从环境变量注入，禁止写进配置文件 */
    @ToString.Exclude
    private String apiKey = "";

    /** 每人每天最多新调用次数 */
    @Min(1)
    @Max(10000)
    private int dailyCallLimit = 20;

    /** 每人每分钟最多新调用次数 */
    @Min(1)
    @Max(1000)
    private int minuteCallLimit = 3;

    /** 同一用户允许同时存在的未完成任务数 */
    @Min(1)
    @Max(10)
    private int maxUnfinishedPerUser = 1;

    /** 工作线程数 */
    @Min(1)
    @Max(16)
    private int workerThreads = 2;

    /** 队列长度；满了直接失败，不无限堆积 */
    @Min(1)
    @Max(1000)
    private int queueCapacity = 20;

    /** 单次 HTTP 超时（秒） */
    @Min(1)
    @Max(120)
    private int timeoutSeconds = 25;

    /** 输出上限（只限制生成部分，不等于总请求 token） */
    @Min(1)
    @Max(4096)
    private int maxOutputTokens = 256;

    /** 系统提示版本，参与 inputHash，改提示词会让缓存自然失效 */
    private String promptVersion = "learning-ai-explain-v1";

    /** 全部输入（题干 + 参考答案 + 学生答案 + 追问 + 上下文）合计上限 */
    @Min(1)
    @Max(32000)
    private int maxInputChars = 8000;

    /** 单条追问上限 */
    @Min(1)
    @Max(1000)
    private int maxMessageChars = 1000;

    /** 落库的讲解文本上限，防止异常长响应撑爆字段 */
    @Min(1)
    @Max(32000)
    private int maxResponseChars = 8000;

    /** 是否已具备真实调用条件 */
    public boolean callable() {
        return enabled
                && apiKey != null && !apiKey.isBlank()
                && baseUrl != null && !baseUrl.isBlank()
                && model != null && !model.isBlank();
    }

    /** 用于 inputHash 的「供应商标识」，只取 host+model，不含密钥 */
    public String providerFingerprint() {
        return (baseUrl == null ? "" : baseUrl) + "|" + (model == null ? "" : model);
    }
}
