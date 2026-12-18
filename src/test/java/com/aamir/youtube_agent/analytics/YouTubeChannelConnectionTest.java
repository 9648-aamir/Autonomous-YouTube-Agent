
package com.aamir.youtube_agent.analytics;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.junit.jupiter.api.Assertions.assertNotNull;

@SpringBootTest
class YouTubeChannelConnectionTest {

    @Autowired
    private YouTubeAnalyticsService youtubeAnalyticsService;

    @Test
    void shouldConnectAndRetrieveUploadedVideos() throws Exception {

        System.out.println("\n==================================");
        System.out.println("YOUTUBE CHANNEL CONNECTION TEST");
        System.out.println("==================================");

        var channel =
                youtubeAnalyticsService.fetchAuthenticatedChannelVideos();

        assertNotNull(channel);
        assertNotNull(channel.channelId());
        assertNotNull(channel.channelTitle());

        System.out.println("Channel Name: " + channel.channelTitle());
        System.out.println("Channel ID: " + channel.channelId());
        System.out.println("Uploads Playlist: " + channel.uploadsPlaylistId());

        System.out.println("Total Uploaded Videos: "
                + channel.videos().size());

        System.out.println("\nRECENT UPLOADED VIDEOS:");

        channel.videos().stream()
                .limit(5)
                .forEach(video -> {
                    System.out.println("----------------------------------");
                    System.out.println("Title: " + video.title());
                    System.out.println("Video ID: " + video.videoId());
                    System.out.println("Duration: " + video.duration());
                    System.out.println("Views: " + video.views());
                    System.out.println("Likes: " + video.likes());
                });

        System.out.println("\nYOUTUBE CONNECTION TEST COMPLETED");
    }
}
