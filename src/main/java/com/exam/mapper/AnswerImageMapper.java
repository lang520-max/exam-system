package com.exam.mapper;

import lombok.Data;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

public interface AnswerImageMapper {

    @Select("SELECT id, record_id, question_id FROM answer_image WHERE record_id = #{recordId} ORDER BY id")
    List<Reference> findByRecord(Long recordId);

    @Select("SELECT id FROM answer_image WHERE record_id = #{recordId} AND question_id = #{questionId} ORDER BY id")
    List<Long> findIds(@Param("recordId") Long recordId, @Param("questionId") Long questionId);

    @Select("""
            SELECT i.id, i.record_id, i.question_id FROM answer_image i
            JOIN exam_record r ON r.id = i.record_id
            WHERE r.exam_id = #{examId} AND r.status IN (1, 2) ORDER BY i.id
            """)
    List<Reference> findSubmittedByExam(Long examId);

    @Select("SELECT content_type, image_data FROM answer_image WHERE record_id = #{recordId} AND id = #{id}")
    Content findContent(@Param("recordId") Long recordId, @Param("id") Long id);

    @Select("SELECT content_type, image_data FROM answer_image WHERE record_id = #{recordId} AND question_id = #{questionId} ORDER BY id")
    List<Content> findForGrading(@Param("recordId") Long recordId, @Param("questionId") Long questionId);

    @Insert("""
            INSERT INTO answer_image (record_id, question_id, content_type, image_data)
            VALUES (#{recordId}, #{questionId}, #{content.contentType}, #{content.imageData})
            """)
    void insert(@Param("recordId") Long recordId, @Param("questionId") Long questionId,
                @Param("content") Content content);

    @Delete("DELETE FROM answer_image WHERE record_id = #{recordId} AND question_id = #{questionId} AND id = #{id}")
    void delete(@Param("recordId") Long recordId, @Param("questionId") Long questionId, @Param("id") Long id);

    @Data
    class Reference {
        private Long id;
        private Long recordId;
        private Long questionId;
    }

    @Data
    class Content {
        private String contentType;
        private byte[] imageData;
    }
}
