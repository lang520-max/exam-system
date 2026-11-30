package com.exam.learning.support;

import com.exam.common.exception.BusinessException;

/**
 * 学习模块的错误码。
 *
 * <p>接口契约要求「message 以稳定短码开头」，例如 {@code [VERSION_CONFLICT] 数据已更新，请刷新}：
 * 前端据此分支，人看到的仍是中文短句。这里把「业务码 + 短码 + 文案」收在一处，
 * 避免各处手写字符串导致同一个冲突在不同接口下给出不同短码。</p>
 */
public final class LearningErrors {

    private LearningErrors() {
    }

    /** 400：参数不合法。 */
    public static BusinessException badRequest(String code, String message) {
        return new BusinessException(400, "[" + code + "] " + message);
    }

    /** 404：不存在或不属于当前用户（不区分二者，避免泄露资源是否存在）。 */
    public static BusinessException notFound(String message) {
        return new BusinessException(404, "[NOT_FOUND] " + message);
    }

    /** 409：版本、状态、幂等冲突。 */
    public static BusinessException conflict(String code, String message) {
        return new BusinessException(409, "[" + code + "] " + message);
    }

    /** 413：答案等文本超长。 */
    public static BusinessException tooLarge(String message) {
        return new BusinessException(413, "[PAYLOAD_TOO_LARGE] " + message);
    }

    /** 429：额度或频率超限（AI 讲解的日限 / 分钟限 / 未完成任务数）。 */
    public static BusinessException tooManyRequests(String code, String message) {
        return new BusinessException(429, "[" + code + "] " + message);
    }

    /** 503：依赖能力暂不可用（AI 未启用等），学习作答不受影响。 */
    public static BusinessException unavailable(String code, String message) {
        return new BusinessException(503, "[" + code + "] " + message);
    }
}
