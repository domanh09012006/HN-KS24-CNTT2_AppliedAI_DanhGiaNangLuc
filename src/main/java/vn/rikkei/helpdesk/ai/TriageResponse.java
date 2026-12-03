package vn.rikkei.helpdesk.ai;

import java.util.List;

public record TriageResponse(
        String category,
        String priority,
        List<ArticleItem> articles,
        String replyDraft,
        boolean needsReview,
        String model) {

    public record ArticleItem(Long id, String title) {
    }
}
