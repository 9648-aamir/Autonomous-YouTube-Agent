
package com.aamir.youtube_agent.trends;

import java.util.List;

public record TopicClusterResult(
        String generatedAt,
        int totalVideos,
        int totalClusters,
        int unclassifiedCount,
        List<TopicCluster> clusters,
        List<ScoredTrend> unclassifiedVideos
) {
    public TopicClusterResult {
        clusters = clusters == null ? List.of() : List.copyOf(clusters);
        unclassifiedVideos = unclassifiedVideos == null
                ? List.of()
                : List.copyOf(unclassifiedVideos);
    }
}
