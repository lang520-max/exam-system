package com.exam.learning.persistence;

import com.exam.learning.persistence.row.BankRow;
import com.exam.learning.persistence.row.CategoryCountRow;
import com.exam.learning.persistence.row.QuestionRow;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * 学习模块的题库读取（只读）。
 *
 * <p>不复用 {@code PracticeService.listBanks()}：那个方法的返回值是旧练习页的 VO，
 * 而且会过滤掉 0 题题库。学习模块需要的是「按 bankId 确认范围」的原始数据，
 * 两者耦合只会让将来改旧页面时误伤新模块。</p>
 */
public interface LearningCatalogMapper {

    /** 当前有启用题目的题库（题量为 0 的不返回，点进去只会是空白页）。 */
    List<BankRow> selectBanks();

    /** 某题库各知识点的启用题量；category 为 null 的行表示「未分类」。 */
    List<CategoryCountRow> selectCategoryCounts(@Param("bankId") Long bankId);

    /** 某题库全部启用题的骨架（id / 知识点 / 题型 / 难度），供推荐候选聚合。 */
    List<QuestionRow> selectEnabledQuestions(@Param("bankId") Long bankId);
}
