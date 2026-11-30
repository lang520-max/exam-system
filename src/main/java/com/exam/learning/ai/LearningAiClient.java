package com.exam.learning.ai;

/**
 * 讲解供应商客户端。
 *
 * <p>抽成接口是为了测试：单元/集成测试用假实现断言「调用了几次、带没带上下文」，
 * 不需要真的联网，也不会产生费用。生产实现见 {@link OpenAiCompatibleClient}。</p>
 */
public interface LearningAiClient {

    /** 一次调用的输入。 */
    record Prompt(String system, String user, String model, int maxOutputTokens) {
    }

    /**
     * 一次调用的输出。
     *
     * @param text             纯文本回答
     * @param promptTokens     供应商返回的用量；没有就保持 null，不编造
     * @param completionTokens 同上
     */
    record Completion(String text, Long promptTokens, Long completionTokens) {
    }

    /**
     * 发起一次调用。
     *
     * @throws LearningAiException 分类后的失败；{@code uncertain=true} 表示请求可能已被供应商处理
     */
    Completion complete(Prompt prompt);

    /** 调用失败。{@code code} 会落库，前端只看到短码，看不到供应商原始错误体。 */
    class LearningAiException extends RuntimeException {

        private final String code;
        private final boolean uncertain;

        public LearningAiException(String code, String message, boolean uncertain, Throwable cause) {
            super(message, cause);
            this.code = code;
            this.uncertain = uncertain;
        }

        public String code() {
            return code;
        }

        /** true = 请求可能已经到达供应商（超时/断线/5xx），结果无法确认，不能自动重试。 */
        public boolean uncertain() {
            return uncertain;
        }
    }
}
