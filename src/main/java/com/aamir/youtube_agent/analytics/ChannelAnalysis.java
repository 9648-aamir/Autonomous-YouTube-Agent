
package com.aamir.youtube_agent.analytics;

import java.util.List;

/**
 * Immutable snapshot of a YouTube channel and its performance.
 */
public record ChannelAnalysis(
        String channelId,
        String channelTitle,
        String channelDescription,
        long subscriberCount,
        long totalViews,
        long totalVideos,
        List<DailyMetric> dailyMetrics
) {

    public ChannelAnalysis {
        dailyMetrics = dailyMetrics == null
                ? List.of()
                : List.copyOf(dailyMetrics);
    }

    /**
     * Daily YouTube Analytics performance metrics.
     */
    public record DailyMetric(
            String date,
            long views,
            double estimatedMinutesWatched,
            double averageViewDurationSeconds,
            long subscribersGained
    ) {
    }
}
