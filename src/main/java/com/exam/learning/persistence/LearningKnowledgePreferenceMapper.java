package com.exam.learning.persistence;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.exam.learning.persistence.entity.LearningKnowledgePreference;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.List;

/** 知识点自评 Mapper。版本冲突用条件更新表达，不读后写。 */
public interface LearningKnowledgePreferenceMapper extends BaseMapper<LearningKnowledgePreference> {

    List<LearningKnowledgePreference> selectByBank(@Param("userId") Long userId,
                                                   @Param("bankId") Long bankId);

    LearningKnowledgePreference selectOne(@Param("userId") Long userId,
                                          @Param("bankId") Long bankId,
                                          @Param("category") String category);

    int updateLevel(@Param("id") Long id,
                    @Param("userId") Long userId,
                    @Param("selfLevel") String selfLevel,
                    @Param("expectedVersion") Long expectedVersion,
                    @Param("updatedAt") LocalDateTime updatedAt);

    int deleteOne(@Param("id") Long id,
                  @Param("userId") Long userId,
                  @Param("expectedVersion") Long expectedVersion);
}
