package com.exam.learning.dto.response;

/**
 * 主观题自评结果：更新后的本题 + 会话的新汇总。
 *
 * <p>为什么要把 session 汇总一起返回：自评会改变「已确定得分」与「待评价数量」，
 * 前端如果只拿 item，就得再发一次详情请求才能刷新页头；
 * 而多一次请求就多一次「刷新前用户看到了旧总分」的窗口。</p>
 */
public record SelfGradeVO(SessionDetailVO.ItemVO item, TotalsVO session) {

    /**
     * @param knownScore     已确定训练分（可负）
     * @param pendingCount   待评价数量；大于 0 时前端不得称之为「最终成绩」
     * @param scoreFinalized 会话已结束且无待评价题时才为 true
     */
    public record TotalsVO(String knownScore, int pendingCount, boolean scoreFinalized) {
    }
}
