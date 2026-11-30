package com.exam.learning.dto.request;

import lombok.Data;

/**
 * 自由练题的逐题提交。
 *
 * <p>{@code requestId} 是提交幂等键：网络重试会带同一个 ID，服务端返回原结果而不是判第二次；
 * 同一个 ID 换了答案则 409（说明不是重试，而是前端 bug 或篡改）。</p>
 */
@Data
public class SubmitRequest {

    private String requestId;

    private String answer;

    /** NORMAL / UNSURE / GUESSED；缺省 NORMAL */
    private String confidence;

    private Long expectedVersion;
}
