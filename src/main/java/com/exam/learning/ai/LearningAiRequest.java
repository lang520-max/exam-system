package com.exam.learning.ai;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 一次讲解任务（{@code learning_ai_request}）。状态机见 {@link LearningAiStatus}。 */
@Data
@TableName("learning_ai_request")
public class LearningAiRequest {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    private Long itemId;

    /** 追问时指向上一轮成功任务；首问为 null */
    private Long parentRequestId;

    /** 前端幂等键 */
    private String requestId;

    private String userMessage;

    /** 输入指纹：同用户同指纹才允许复用缓存 */
    private String inputHash;

    private String model;

    private String promptVersion;

    private String status;

    /** 只存讲解正文，不存内部提示词、密钥或供应商原始错误体 */
    private String responseJson;

    private String failureCode;

    private Long promptTokens;

    private Long completionTokens;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
