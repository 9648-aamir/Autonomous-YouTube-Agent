
package com.aamir.youtube_agent.trends;

import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest
class TrendScoringTest {

    @Autowired
    private TrendScoringService trendScoringService;

    @Test
    void shouldScoreAndRankDiscoveredTrends() throws Exception {

        List<ScoredTrend> results =
                trendScoringService.scoreAndSaveTrends();

        assertNotNull(results);

        System.out.println("\n========================================");
        System.out.println("TOP YOUTUBE TRENDS");
        System.out.println("========================================");

        results.stream()
                .limit(15)
                .forEach(trend -> {
                    System.out.println("\nScore: " + trend.totalScore());
                    System.out.println("Category: " + trend.relevanceCategory());
                    System.out.println("Title: " + trend.video().title());
                    System.out.println("Views: " + trend.video().views());
                    System.out.println("Reason: " + trend.scoringReason());
                    System.out.println("URL: " + trend.video().videoUrl());
                });

        System.out.println("\nTotal videos scored: " + results.size());
        System.out.println("========================================");
    }
}
