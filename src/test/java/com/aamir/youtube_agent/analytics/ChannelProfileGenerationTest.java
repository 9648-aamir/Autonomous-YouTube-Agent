
package com.aamir.youtube_agent.analytics;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
class ChannelProfileGenerationTest {

    @Autowired
    private ChannelAnalysisService channelAnalysisService;

    @Test
    void shouldAnalyzeAndSaveChannelProfile() throws Exception {

        System.out.println("\n==================================");
        System.out.println("YOUTUBE CHANNEL PROFILE ANALYSIS");
        System.out.println("==================================");

        ChannelProfile profile =
                channelAnalysisService.analyzeAndSaveChannelProfile();

        assertNotNull(profile);
        assertNotNull(profile.primaryNiche());
        assertFalse(profile.primaryNiche().isBlank());

        System.out.println("Channel: " + profile.channelTitle());
        System.out.println("Videos analyzed: " + profile.videosAnalyzed());
        System.out.println("Primary niche: " + profile.primaryNiche());
        System.out.println("Language: " + profile.primaryLanguage());
        System.out.println("Content tone: " + profile.contentTone());
        System.out.println("Content style: " + profile.contentStyleSummary());

        System.out.println("==================================");
        System.out.println("CHANNEL PROFILE ANALYSIS COMPLETED");
        System.out.println("==================================");
    }
}
