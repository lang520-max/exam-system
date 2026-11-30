package com.exam.learning.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 知识点自评（{@code learning_knowledge_preference}）。
 *
 * <p>主键口径是 {@code (userId, bankId, category)}：不同题库的同名知识点<b>不合并</b>，
 * 因为「英语/语法」和「语文/语法」本来就不是一回事，V1 也不做更细的知识图谱。</p>
 *
 * <p>{@code selfLevel} 只允许 UNFAMILIAR / REVIEW / FAMILIAR —— 删除偏好用 DELETE，
 * 不是写一条 UNSET：没有记录才是 UNSET，混进来会让「从未自评」和「自评后清空」
 * 在统计上无法区分。</p>
 */
@Data
@TableName("learning_knowledge_preference")
public class LearningKnowledgePreference {

    public static final String UNFAMILIAR = "UNFAMILIAR";
    public static final String REVIEW = "REVIEW";
    public static final String FAMILIAR = "FAMILIAR";
    public static final String UNSET = "UNSET";

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    private Long bankId;

    private String category;

    private String selfLevel;

    private LocalDateTime updatedAt;

    private Long version;
}
