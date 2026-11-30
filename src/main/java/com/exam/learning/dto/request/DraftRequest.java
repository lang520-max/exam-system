package com.exam.learning.dto.request;

import lombok.Data;

/** 暂存作答：只写草稿，不判分、不给反馈。 */
@Data
public class DraftRequest {

    private String answer;

    /** 乐观锁版本；为 null 表示不校验（兼容只保存不校验的调用方） */
    private Long expectedVersion;
}
