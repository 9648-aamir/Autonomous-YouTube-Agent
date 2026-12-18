
package com.aamir.youtube_agent.trends;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(
        name = "trend.clustering.run",
        havingValue = "true"
)
public class TopicClusteringRunner implements ApplicationRunner {

    private static final Logger log =
            LoggerFactory.getLogger(TopicClusteringRunner.class);

    private final TopicClusterService topicClusterService;

    public TopicClusteringRunner(TopicClusterService topicClusterService) {
        this.topicClusterService = topicClusterService;
    }

    @Override
    public void run(ApplicationArguments args) throws Exception {

        log.info("Manual topic clustering execution started.");

        TopicClusterResult result =
                topicClusterService.clusterAndSaveTopics();

        log.info("======================================");
        log.info("TOPIC CLUSTERING COMPLETED");
        log.info("Total videos: {}", result.totalVideos());
        log.info("Total clusters: {}", result.totalClusters());
        log.info("Unclassified videos: {}", result.unclassifiedCount());
        log.info("======================================");
    }
}
