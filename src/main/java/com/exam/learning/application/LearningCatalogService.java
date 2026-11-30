package com.exam.learning.application;

import com.exam.auth.JwtUser;
import com.exam.learning.ai.LearningAiProperties;
import com.exam.learning.config.LearningProperties;
import com.exam.learning.domain.KnowledgeMasteryPolicy;
import com.exam.learning.dto.request.PreferenceRequest;
import com.exam.learning.dto.response.BankVO;
import com.exam.learning.dto.response.ConfigVO;
import com.exam.learning.dto.response.KnowledgeVO;
import com.exam.learning.dto.response.PaperVO;
import com.exam.learning.dto.response.PreferenceVO;
import com.exam.learning.persistence.LearningCatalogMapper;
import com.exam.learning.persistence.LearningKnowledgePreferenceMapper;
import com.exam.learning.persistence.LearningSessionItemMapper;
import com.exam.learning.persistence.entity.LearningKnowledgePreference;
import com.exam.learning.persistence.row.BankRow;
import com.exam.learning.persistence.row.CategoryCountRow;
import com.exam.learning.persistence.row.SubjectiveStatRow;
import com.exam.learning.support.LearningErrors;
import com.exam.learning.support.LearningTime;
import com.exam.mapper.QuestionBankMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 学习页的「设置 / 题库 / 试卷 / 知识点」四块只读数据，以及知识点自评的写入。
 *
 * <p>没有知识点自评时返回 UNSET（version 为 null），没有证据时两个 rate 为 null、
 * 等级 INSUFFICIENT —— <b>不造 0 分</b>。「还没练过」和「练了但全错」是两件事，
 * 前者不该显示成 0% 正确率。</p>
 */
@Service
public class LearningCatalogService {

    private static final Set<String> SELF_LEVELS = Set.of(
            LearningKnowledgePreference.UNFAMILIAR,
            LearningKnowledgePreference.REVIEW,
            LearningKnowledgePreference.FAMILIAR);

    private final LearningProperties properties;
    private final LearningAiProperties aiProperties;
    private final LearningCatalogMapper catalogMapper;
    private final LearningKnowledgePreferenceMapper preferenceMapper;
    private final LearningSessionItemMapper itemMapper;
    private final LearningMasteryService masteryService;
    private final LearningExamAccess examAccess;
    private final QuestionBankMapper bankMapper;
    private final LearningTime time;

    public LearningCatalogService(LearningProperties properties,
                                  LearningAiProperties aiProperties,
                                  LearningCatalogMapper catalogMapper,
                                  LearningKnowledgePreferenceMapper preferenceMapper,
                                  LearningSessionItemMapper itemMapper,
                                  LearningMasteryService masteryService,
                                  LearningExamAccess examAccess,
                                  QuestionBankMapper bankMapper,
                                  LearningTime time) {
        this.properties = properties;
        this.aiProperties = aiProperties;
        this.catalogMapper = catalogMapper;
        this.preferenceMapper = preferenceMapper;
        this.itemMapper = itemMapper;
        this.masteryService = masteryService;
        this.examAccess = examAccess;
        this.bankMapper = bankMapper;
        this.time = time;
    }

    public ConfigVO config() {
        BigDecimal ratio = properties.getDefaultPenaltyRatio().setScale(4, java.math.RoundingMode.HALF_UP);
        // aiEnabled 反映真实状态：前端据此决定要不要显示「讲解这道题」按钮
        return ConfigVO.of(ratio.toPlainString(), properties.getMaxRandomCount(),
                properties.getMaxPaperCount(), aiProperties.callable());
    }

    public List<BankVO> banks() {
        List<BankVO> result = new ArrayList<>();
        for (BankRow row : nullSafe(catalogMapper.selectBanks())) {
            result.add(new BankVO(row.getId(), row.getName(), row.getSubject(),
                    row.getTotal() == null ? 0 : row.getTotal()));
        }
        return result;
    }

    public List<PaperVO> papers(JwtUser user, Long bankId) {
        return examAccess.listPapers(user, bankId);
    }

    /** 知识点自评 + 近期表现。 */
    public KnowledgeVO knowledge(Long userId, Long bankId) {
        requireBank(bankId);
        LocalDateTime now = time.now();
        Map<String, KnowledgeMasteryPolicy.Summary> summaries = masteryService.summaries(userId, bankId, now);
        Map<String, LearningKnowledgePreference> preferences = new HashMap<>();
        for (LearningKnowledgePreference preference : nullSafe(preferenceMapper.selectByBank(userId, bankId))) {
            preferences.put(preference.getCategory(), preference);
        }
        Map<String, SubjectiveStatRow> subjective = new HashMap<>();
        for (SubjectiveStatRow row : nullSafe(itemMapper.selectSubjectiveStats(userId, bankId))) {
            subjective.put(LearningMasteryService.key(row.getCategory()), row);
        }

        List<KnowledgeVO.CategoryVO> categories = new ArrayList<>();
        for (CategoryCountRow row : nullSafe(catalogMapper.selectCategoryCounts(bankId))) {
            String category = blankToNull(row.getCategory());
            String key = LearningMasteryService.key(category);
            LearningKnowledgePreference preference = preferences.get(key);
            KnowledgeMasteryPolicy.Summary summary = summaries.get(key);
            SubjectiveStatRow stat = subjective.get(key);
            categories.add(new KnowledgeVO.CategoryVO(
                    category,
                    row.getTotal() == null ? 0 : row.getTotal(),
                    // 未分类的题可以练、可以记录，但不提供「空分类自评」——
                    // 一个没有名字的知识点，自评了也无法在界面上表达
                    category != null,
                    preference == null ? LearningKnowledgePreference.UNSET : preference.getSelfLevel(),
                    preference == null ? null : preference.getVersion(),
                    objective(summary),
                    new KnowledgeVO.SubjectiveVO(
                            stat == null || stat.getEvaluatedCount() == null ? 0 : stat.getEvaluatedCount(),
                            stat == null || stat.getPendingCount() == null ? 0 : stat.getPendingCount())));
        }
        // 有名字的知识点按名称排前面，未分类固定排最后：它不是一个「可比较的选项」
        categories.sort(Comparator
                .comparing((KnowledgeVO.CategoryVO c) -> c.category() == null)
                .thenComparing(c -> c.category() == null ? "" : c.category()));
        return new KnowledgeVO(bankId, KnowledgeMasteryPolicy.VERSION, categories);
    }

    private KnowledgeVO.ObjectiveVO objective(KnowledgeMasteryPolicy.Summary summary) {
        if (summary == null) {
            summary = LearningMasteryService.emptySummary();
        }
        return new KnowledgeVO.ObjectiveVO(
                summary.sampleCount(),
                summary.distinctDays(),
                summary.correctCount(),
                rate(summary.accuracy()),
                rate(summary.evidenceRate()),
                summary.level().name());
    }

    private static String rate(BigDecimal value) {
        return value == null ? null : value.setScale(4, java.math.RoundingMode.HALF_UP).toPlainString();
    }

    /**
     * 写入知识点自评。
     *
     * <p>首次写入要求 {@code expectedVersion} 为空：如果前端拿着一个「旧版本号」来写，
     * 说明它看到的页面状态和库里不一致（可能另一个标签页刚改过），此时 409 比覆盖更安全。</p>
     */
    @Transactional
    public PreferenceVO savePreference(Long userId, PreferenceRequest request) {
        if (request == null) {
            throw LearningErrors.badRequest("VALIDATION", "请求体不能为空");
        }
        Long bankId = request.getBankId();
        requireBank(bankId);
        String category = blankToNull(request.getCategory());
        if (category == null) {
            throw LearningErrors.badRequest("VALIDATION", "category 不能为空");
        }
        String level = request.getSelfLevel() == null ? null
                : request.getSelfLevel().trim().toUpperCase(java.util.Locale.ROOT);
        if (level == null || (!SELF_LEVELS.contains(level) && !LearningKnowledgePreference.UNSET.equals(level))) {
            throw LearningErrors.badRequest("VALIDATION",
                    "selfLevel 只能是 UNFAMILIAR / REVIEW / FAMILIAR / UNSET");
        }
        requireCategoryExists(bankId, category);

        LearningKnowledgePreference existing = preferenceMapper.selectOne(userId, bankId, category);
        LocalDateTime now = time.now();

        if (existing == null) {
            if (request.getExpectedVersion() != null) {
                throw LearningErrors.conflict("VERSION_CONFLICT", "该知识点还没有自评记录，请刷新后重试");
            }
            if (LearningKnowledgePreference.UNSET.equals(level)) {
                // 删除一个本来就不存在的偏好：结果就是「没有偏好」，直接返回，不写空行
                return new PreferenceVO(bankId, category, LearningKnowledgePreference.UNSET, null);
            }
            LearningKnowledgePreference preference = new LearningKnowledgePreference();
            preference.setUserId(userId);
            preference.setBankId(bankId);
            preference.setCategory(category);
            preference.setSelfLevel(level);
            preference.setUpdatedAt(now);
            preference.setVersion(0L);
            preferenceMapper.insert(preference);
            return new PreferenceVO(bankId, category, level, 0L);
        }

        if (request.getExpectedVersion() == null
                || !request.getExpectedVersion().equals(existing.getVersion())) {
            throw LearningErrors.conflict("VERSION_CONFLICT", "自评已被修改，请刷新后重试");
        }
        if (LearningKnowledgePreference.UNSET.equals(level)) {
            int rows = preferenceMapper.deleteOne(existing.getId(), userId, existing.getVersion());
            if (rows == 0) {
                throw LearningErrors.conflict("VERSION_CONFLICT", "自评已被修改，请刷新后重试");
            }
            return new PreferenceVO(bankId, category, LearningKnowledgePreference.UNSET, null);
        }
        int rows = preferenceMapper.updateLevel(existing.getId(), userId, level,
                existing.getVersion(), now);
        if (rows == 0) {
            throw LearningErrors.conflict("VERSION_CONFLICT", "自评已被修改，请刷新后重试");
        }
        return new PreferenceVO(bankId, category, level, existing.getVersion() + 1);
    }

    private void requireBank(Long bankId) {
        if (bankId == null || bankId <= 0 || bankMapper.selectById(bankId) == null) {
            throw LearningErrors.notFound("题库不存在");
        }
    }

    /** 知识点必须真实存在于该题库的启用题中，避免自评一堆拼错的标签。 */
    private void requireCategoryExists(Long bankId, String category) {
        Set<String> categories = new HashSet<>();
        for (CategoryCountRow row : nullSafe(catalogMapper.selectCategoryCounts(bankId))) {
            String value = blankToNull(row.getCategory());
            if (value != null) {
                categories.add(value);
            }
        }
        if (!categories.contains(category)) {
            throw LearningErrors.badRequest("VALIDATION", "该知识点不属于这个题库");
        }
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static <T> List<T> nullSafe(List<T> list) {
        return list == null ? List.of() : list;
    }
}
