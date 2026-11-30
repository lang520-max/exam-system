package com.exam.learning.application;

import com.exam.learning.dto.response.SessionDetailVO;
import com.exam.learning.dto.response.SessionPageVO;
import com.exam.learning.dto.response.SessionSummaryVO;
import com.exam.learning.persistence.LearningSessionItemMapper;
import com.exam.learning.persistence.LearningSessionMapper;
import com.exam.learning.persistence.entity.LearningSession;
import com.exam.learning.persistence.entity.LearningSessionItem;
import com.exam.learning.support.LearningErrors;
import com.exam.learning.support.LearningTime;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/** 学习会话的读路径：详情、历史分页、过期扫描。 */
@Service
public class LearningSessionReader {

    private static final int MAX_PAGE_SIZE = 50;

    private final LearningSessionMapper sessionMapper;
    private final LearningSessionItemMapper itemMapper;
    private final LearningViewAssembler assembler;
    private final LearningTime time;

    public LearningSessionReader(LearningSessionMapper sessionMapper,
                                 LearningSessionItemMapper itemMapper,
                                 LearningViewAssembler assembler,
                                 LearningTime time) {
        this.sessionMapper = sessionMapper;
        this.itemMapper = itemMapper;
        this.assembler = assembler;
        this.time = time;
    }

    @Transactional(readOnly = true)
    public SessionDetailVO detail(Long sessionId, Long userId) {
        LearningSession session = sessionMapper.selectByIdAndUser(sessionId, userId);
        if (session == null) {
            throw LearningErrors.notFound("练习会话不存在");
        }
        List<LearningSessionItem> items = itemMapper.selectBySession(sessionId, userId);
        return assembler.detail(session, items == null ? List.of() : items);
    }

    @Transactional(readOnly = true)
    public SessionPageVO page(Long userId, int page, int size, Long bankId, String status) {
        int safePage = Math.max(1, page);
        int safeSize = size <= 0 ? 20 : Math.min(size, MAX_PAGE_SIZE);
        String normalizedStatus = normalizeStatus(status);
        long total = sessionMapper.countPage(userId, bankId, normalizedStatus);
        List<LearningSession> rows = total == 0 ? List.of()
                : sessionMapper.selectPage(userId, bankId, normalizedStatus,
                        (safePage - 1) * safeSize, safeSize);
        List<SessionSummaryVO> records = new ArrayList<>();
        for (LearningSession row : rows == null ? List.<LearningSession>of() : rows) {
            records.add(assembler.summary(row));
        }
        return new SessionPageVO(records, total, safePage, safeSize);
    }

    /**
     * 过期扫描：只返回 ID。
     *
     * <p>不在扫描阶段就把会话读出来并结束 —— 一批 50 个会话如果都在同一个事务里结束，
     * 事务会长到能拖住提交按钮。每个会话各自一个短事务（见 {@code closeExpiredById}）。</p>
     */
    public List<Long> findExpiredIds(int limit) {
        LocalDateTime now = time.now();
        List<Long> ids = sessionMapper.selectExpiredIds(now, limit);
        return ids == null ? List.of() : ids;
    }

    private String normalizeStatus(String status) {
        if (status == null || status.isBlank()) {
            return null;
        }
        String value = status.trim().toUpperCase(java.util.Locale.ROOT);
        if (!LearningSession.STATUS_ACTIVE.equals(value)
                && !LearningSession.STATUS_FINISHED.equals(value)
                && !LearningSession.STATUS_ABANDONED.equals(value)) {
            throw LearningErrors.badRequest("VALIDATION", "status 只能是 ACTIVE / FINISHED / ABANDONED");
        }
        return value;
    }
}
