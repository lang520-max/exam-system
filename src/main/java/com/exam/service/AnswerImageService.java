package com.exam.service;

import com.exam.auth.JwtUser;
import com.exam.common.constant.QuestionType;
import com.exam.common.exception.BusinessException;
import com.exam.entity.Exam;
import com.exam.entity.ExamRecord;
import com.exam.entity.Question;
import com.exam.entity.QuestionBank;
import com.exam.mapper.AnswerImageMapper;
import com.exam.mapper.ExamMapper;
import com.exam.mapper.ExamRecordMapper;
import com.exam.mapper.QuestionBankMapper;
import com.exam.mapper.QuestionMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static com.exam.common.constant.RecordStatus.GRADED;
import static com.exam.common.constant.RecordStatus.ONGOING;
import static com.exam.common.constant.RecordStatus.PENDING_GRADE;

@Service
public class AnswerImageService {

    private static final int MAX_IMAGES = 3;
    private static final int MAX_BYTES = 5 * 1024 * 1024;
    private static final int MAX_PIXELS = 25_000_000;
    private static final Set<String> SUBJECTS = Set.of("数学", "高等数学", "高数", "英语", "大学英语",
            "计算机", "计算机基础", "大学计算机基础", "math", "mathematics", "english", "computer", "computer science");

    private final AnswerImageMapper imageMapper;
    private final ExamRecordMapper recordMapper;
    private final ExamMapper examMapper;
    private final QuestionBankMapper bankMapper;
    private final QuestionMapper questionMapper;
    private final ExamRuleService examRuleService;

    public AnswerImageService(AnswerImageMapper imageMapper, ExamRecordMapper recordMapper,
                              ExamMapper examMapper, QuestionBankMapper bankMapper,
                              QuestionMapper questionMapper, ExamRuleService examRuleService) {
        this.imageMapper = imageMapper;
        this.recordMapper = recordMapper;
        this.examMapper = examMapper;
        this.bankMapper = bankMapper;
        this.questionMapper = questionMapper;
        this.examRuleService = examRuleService;
    }

    public boolean supportsImages(Exam exam) {
        QuestionBank bank = bankMapper.selectById(exam.getBankId());
        return bank != null && bank.getSubject() != null
                && SUBJECTS.contains(bank.getSubject().strip().toLowerCase(Locale.ROOT));
    }

    @Transactional
    public List<Long> upload(Long recordId, Long questionId, Long userId, MultipartFile file) {
        AnswerImageMapper.Content content = readImage(file);
        Exam exam = lockEditableRecord(recordId, userId);
        if (!supportsImages(exam) || examRuleService.parseSnapshot(exam.getQuestionSnapshot()).stream()
                .noneMatch(item -> questionId.equals(item.getQuestionId()))) {
            throw new BusinessException("该题不支持上传作答图片");
        }
        Question question = examRuleService.getExamQuestions(exam).stream()
                .filter(item -> questionId.equals(item.getId())).findFirst().orElse(null);
        if (question == null || question.getType() == null || !QuestionType.isSubjective(question.getType())) {
            throw new BusinessException("该题不支持上传作答图片");
        }
        if (imageMapper.findIds(recordId, questionId).size() >= MAX_IMAGES) {
            throw new BusinessException("每道题最多上传 3 张图片");
        }
        imageMapper.insert(recordId, questionId, content);
        return imageMapper.findIds(recordId, questionId);
    }

    @Transactional
    public List<Long> delete(Long recordId, Long questionId, Long imageId, Long userId) {
        lockEditableRecord(recordId, userId);
        imageMapper.delete(recordId, questionId, imageId);
        return imageMapper.findIds(recordId, questionId);
    }

    public AnswerImageMapper.Content get(Long recordId, Long imageId, JwtUser user) {
        ExamRecord record = recordMapper.selectById(recordId);
        if (record == null) {
            throw new BusinessException(404, "考试记录不存在");
        }
        if (!user.getId().equals(record.getUserId())) {
            boolean submitted = record.getStatus() == PENDING_GRADE || record.getStatus() == GRADED;
            Exam exam = submitted && user.isTeacher() ? examMapper.selectById(record.getExamId()) : null;
            if (exam == null || !(user.isAdmin() || user.getId().equals(exam.getCreatedBy()))) {
                throw new BusinessException(403, "无权查看这张作答图片");
            }
        }
        AnswerImageMapper.Content content = imageMapper.findContent(recordId, imageId);
        if (content == null) {
            throw new BusinessException(404, "作答图片不存在");
        }
        return content;
    }

    public Map<Long, List<Long>> imagesByQuestion(Long recordId) {
        Map<Long, List<Long>> result = new LinkedHashMap<>();
        for (AnswerImageMapper.Reference image : imageMapper.findByRecord(recordId)) {
            result.computeIfAbsent(image.getQuestionId(), id -> new ArrayList<>()).add(image.getId());
        }
        return result;
    }

    public Map<Long, Map<Long, List<Long>>> submittedImagesByRecord(Long examId) {
        Map<Long, Map<Long, List<Long>>> result = new LinkedHashMap<>();
        for (AnswerImageMapper.Reference image : imageMapper.findSubmittedByExam(examId)) {
            result.computeIfAbsent(image.getRecordId(), id -> new LinkedHashMap<>())
                    .computeIfAbsent(image.getQuestionId(), id -> new ArrayList<>()).add(image.getId());
        }
        return result;
    }

    private Exam lockEditableRecord(Long recordId, Long userId) {
        // 与交卷共用同一行锁，确保交卷完成后图片不会再被追加或删除。
        ExamRecord record = recordMapper.selectByIdForUpdate(recordId);
        if (record == null) {
            throw new BusinessException(404, "考试记录不存在");
        }
        if (!userId.equals(record.getUserId())) {
            throw new BusinessException(403, "只能编辑自己的作答图片");
        }
        if (record.getStatus() != ONGOING) {
            throw new BusinessException(409, "考试已经结束，无法修改作答图片");
        }
        Exam exam = examMapper.selectById(record.getExamId());
        if (exam == null) {
            throw new BusinessException(404, "试卷不存在");
        }
        if (record.getStartTime() != null && exam.getDuration() != null
                && !LocalDateTime.now().isBefore(ExamService.effectiveDeadline(record, exam))) {
            throw new BusinessException(409, "考试已到截止时间，无法修改作答图片");
        }
        return exam;
    }

    private AnswerImageMapper.Content readImage(MultipartFile file) {
        if (file.isEmpty() || file.getSize() > MAX_BYTES) {
            throw new BusinessException("请选择不超过 5 MB 的 JPG 或 PNG 图片");
        }
        try {
            byte[] bytes = file.getBytes();
            try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
                var readers = ImageIO.getImageReaders(input);
                if (!readers.hasNext()) {
                    throw new BusinessException("无法读取图片，请上传有效的 JPG 或 PNG");
                }
                ImageReader reader = readers.next();
                try {
                    String contentType = switch (reader.getFormatName().toUpperCase(Locale.ROOT)) {
                        case "JPEG" -> "image/jpeg";
                        case "PNG" -> "image/png";
                        default -> throw new BusinessException("仅支持 JPG 和 PNG 图片");
                    };
                    reader.setInput(input, true, true);
                    int width = reader.getWidth(0);
                    int height = reader.getHeight(0);
                    if ((long) width * height > MAX_PIXELS || Math.max(width, height) > 8000) {
                        throw new BusinessException("图片分辨率过大，请缩小后重新上传");
                    }
                    ImageReadParam params = reader.getDefaultReadParam();
                    params.setSourceSubsampling(8, 8, 0, 0);
                    reader.read(0, params).flush();
                    AnswerImageMapper.Content content = new AnswerImageMapper.Content();
                    content.setContentType(contentType);
                    content.setImageData(bytes);
                    return content;
                } finally {
                    reader.dispose();
                }
            }
        } catch (IOException e) {
            throw new BusinessException("无法读取图片，请上传有效的 JPG 或 PNG");
        }
    }
}
