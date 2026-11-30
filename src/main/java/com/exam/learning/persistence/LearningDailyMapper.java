package com.exam.learning.persistence;

import com.exam.learning.dto.response.DailyPlanVO;
import org.apache.ibatis.annotations.Param;
import java.util.List;

public interface LearningDailyMapper {
    List<DailyPlanVO.TaskVO> selectActiveTasks(@Param("userId") Long userId, @Param("bankId") Long bankId);
}
