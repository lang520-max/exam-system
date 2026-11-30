package com.exam.learning.dto.request;

import lombok.Data;

/**
 * 请求单题讲解 / 追问。
 *
 * <p>{@code message} 可以为空：服务器会用「请简短讲解本题并指出我的作答问题」。
 * 追问时把上一轮成功任务的 id 放进 {@code parentRequestId}。</p>
 */
@Data
public class ExplanationRequest {

    private String requestId;

    private String message;

    private Long parentRequestId;
}
