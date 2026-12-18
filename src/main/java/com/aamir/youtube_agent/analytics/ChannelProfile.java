
package com.aamir.youtube_agent.analytics;

import java.util.List;

public record ChannelProfile(
        String channelId,
        String channelTitle,
        String channelDescription,
        String analyzedAt,
        int videosAnalyzed,
        String primaryNiche,
        List<String> secondaryNiches,
        String primaryLanguage,
        String contentTone,
        List<String> contentFormats,
        List<String> recurringTopics,
        List<String> titlePatterns,
        String contentStyleSummary,
        List<String> supportingEvidence,
        List<String> analysisLimitations
) {
    public ChannelProfile {
        secondaryNiches = safeList(secondaryNiches);
        contentFormats = safeList(contentFormats);
        recurringTopics = safeList(recurringTopics);
        titlePatterns = safeList(titlePatterns);
        supportingEvidence = safeList(supportingEvidence);
        analysisLimitations = safeList(analysisLimitations);
    }

    private static List<String> safeList(List<String> values) {
        return values == null ? List.of() : List.copyOf(values);
    }
}
