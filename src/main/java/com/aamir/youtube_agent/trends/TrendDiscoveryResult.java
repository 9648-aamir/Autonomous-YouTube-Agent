package com.aamir.youtube_agent.trends;

import java.util.List;

public record TrendDiscoveryResult(
        String niche,
        String region,
        String discoveredAt,
        int totalVideos,
        List<TrendVideo> videos
) {
    public TrendDiscoveryResult {
        videos = videos == null ? List.of() : List.copyOf(videos);
    }
}
