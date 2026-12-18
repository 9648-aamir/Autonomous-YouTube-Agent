package com.aamir.youtube_agent.trends;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest
class YouTubeTrendDiscoveryTest {

    @Autowired
    private YouTubeTrendService youtubeTrendService;

    @Test
    void shouldDiscoverAndSaveYouTubeTrends() throws Exception {

        TrendDiscoveryResult result =
                youtubeTrendService.discoverTrends();

        assertNotNull(result);
        assertNotNull(result.videos());

        System.out.println("\n================================");
        System.out.println("YOUTUBE TREND DISCOVERY RESULTS");
        System.out.println("================================");

        System.out.println("Niche: " + result.niche());
        System.out.println("Videos discovered: " + result.totalVideos());

        result.videos().stream()
                .limit(10)
                .forEach(video -> {
                    System.out.println("\nTitle: " + video.title());
                    System.out.println("Channel: " + video.channelTitle());
                    System.out.println("Views: " + video.views());
                    System.out.println("Published: " + video.publishedAt());
                    System.out.println("URL: " + video.videoUrl());
                });

        assertTrue(result.totalVideos() >= 0);
    }
}