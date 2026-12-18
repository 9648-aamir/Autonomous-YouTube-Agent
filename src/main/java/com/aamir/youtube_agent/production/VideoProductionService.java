package com.aamir.youtube_agent.production;

import com.aamir.youtube_agent.brain.ContentBrainService;
import com.aamir.youtube_agent.brain.ContentBrainService.VideoPlan;
import com.aamir.youtube_agent.media.MediaFactoryService;
import com.aamir.youtube_agent.media.MediaFactoryService.GeneratedMedia;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Set;

@Service
public class VideoProductionService {

    private static final Logger logger =
            LoggerFactory.getLogger(VideoProductionService.class);

    private final ContentBrainService contentBrainService;
    private final MediaFactoryService mediaFactoryService;

    public VideoProductionService(
            ContentBrainService contentBrainService,
            MediaFactoryService mediaFactoryService) {

        this.contentBrainService = contentBrainService;
        this.mediaFactoryService = mediaFactoryService;
    }

    /**
     * Generates a video plan using Ollama and produces
     * the final MP4 using the media pipeline.
     */
    public ProductionResult produceVideo(
            String niche,
            String channelContext,
            List<String> trends,
            Set<String> uploadedTopics,
            String format)
            throws IOException, InterruptedException {

        Objects.requireNonNull(trends, "Trends cannot be null");
        Objects.requireNonNull(
                uploadedTopics,
                "Uploaded topics cannot be null"
        );

        logger.info("Starting autonomous video production");
        logger.info("Channel niche: {}", niche);
        logger.info("Available trends: {}", trends.size());

        // STEP 1: Generate and validate the video plan using Ollama.
        logger.info("Step 1/2: Generating video plan");

        VideoPlan videoPlan =
                contentBrainService.generateVideoPlan(
                        niche,
                        channelContext,
                        trends,
                        uploadedTopics,
                        format
                );

        logger.info(
                "Video plan ready. Title: {}. Scenes: {}",
                videoPlan.title(),
                videoPlan.scenes().size()
        );

        // STEP 2: Generate images, narration and final MP4.
        logger.info("Step 2/2: Generating video media");

        GeneratedMedia generatedMedia =
                mediaFactoryService.generateMedia(videoPlan);

        Path finalVideo = generatedMedia.finalVideoPath();

        if (finalVideo == null || !java.nio.file.Files.isRegularFile(finalVideo)) {
            throw new IOException(
                    "Video production completed without a valid MP4 file"
            );
        }

        logger.info("Video production completed successfully");
        logger.info("Video title: {}", videoPlan.title());
        logger.info("Final video: {}", finalVideo);

        return new ProductionResult(
                videoPlan,
                generatedMedia,
                finalVideo
        );
    }

    public record ProductionResult(
            VideoPlan videoPlan,
            GeneratedMedia generatedMedia,
            Path finalVideoPath) {
    }
}

