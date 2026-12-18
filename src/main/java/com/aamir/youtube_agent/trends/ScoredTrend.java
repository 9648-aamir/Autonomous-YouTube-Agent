package com.aamir.youtube_agent.trends;

public record ScoredTrend(
        TrendVideo video,
        double totalScore,
        double relevanceScore,
        double freshnessScore,
        double engagementScore,
        double viewVelocityScore,
        String relevanceCategory,
        String scoringReason
) {
}
