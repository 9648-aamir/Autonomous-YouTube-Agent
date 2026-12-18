
package com.aamir.youtube_agent.trends;

import java.util.List;

public record TopicCluster(
        String topic,
        int videoCount,
        int uniqueChannelCount,
        double medianScore,
        double averageFreshnessScore,
        List<ScoredTrend> videos
) {
    public TopicCluster {
        videos = videos == null ? List.of() : List.copyOf(videos);
    }
}
