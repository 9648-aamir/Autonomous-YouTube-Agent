package com.aamir.youtube_agent.trends;

public record TrendVideo(
        String videoId,
        String title,
        String description,
        String channelTitle,
        String publishedAt,
        String thumbnailUrl,
        String duration,
        long views,
        long likes,
        long comments,
        String searchQuery
) {
    public String videoUrl() {
        return "https://www.youtube.com/watch?v=" + videoId;
    }
}
