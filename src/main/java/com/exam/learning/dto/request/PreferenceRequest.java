package com.exam.learning.dto.request;

import lombok.Data;

/**
 * 知识点自评。
 *
 * <p>{@code expectedVersion}：首次写入传 null；修改必须与当前 version 一致。
 * {@code selfLevel=UNSET} 表示删除偏好，同样要校验版本 —— 否则「两个标签页都点删除」
 * 会有一个静默成功，让人以为状态是对的。</p>
 */
@Data
public class PreferenceRequest {

    private Long bankId;

    private String category;

    /** UNFAMILIAR / REVIEW / FAMILIAR / UNSET */
    private String selfLevel;

    private Long expectedVersion;
}
