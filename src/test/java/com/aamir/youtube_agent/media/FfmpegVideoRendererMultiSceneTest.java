
package com.aamir.youtube_agent.media;

import com.aamir.youtube_agent.media.ImageGenerationService.ImageAsset;
import com.aamir.youtube_agent.media.MediaFactoryService.AudioAsset;
import org.springframework.test.util.ReflectionTestUtils;
import org.junit.jupiter.api.Test;

import javax.sound.sampled.AudioSystem;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

class FfmpegVideoRendererMultiSceneTest {

    @Test
    void shouldRenderTwoScenesWithFadeTransition() throws Exception {

        Path existingJob = Path.of(
                "output/media/20261122-180514-7323fabb"
        ).toAbsolutePath().normalize();

        Path imagePath = existingJob.resolve("scene-001.jpg");
        Path audioPath = existingJob.resolve("scene-001.wav");

        assertTrue(Files.isRegularFile(imagePath),
                "Existing scene image was not found: " + imagePath);

        assertTrue(Files.isRegularFile(audioPath),
                "Existing narration audio was not found: " + audioPath);

        double duration;

        try (var audio = AudioSystem.getAudioInputStream(audioPath.toFile())) {
            duration = audio.getFrameLength()
                    / (double) audio.getFormat().getFrameRate();
        }

        long imageSize = Files.size(imagePath);
        long audioSize = Files.size(audioPath);

        // Reuse the existing files as two separate test scenes.
        List<ImageAsset> images = List.of(
                new ImageAsset(1, imagePath, "Test scene 1", imageSize),
                new ImageAsset(2, imagePath, "Test scene 2", imageSize)
        );

        List<AudioAsset> audios = List.of(
                new AudioAsset(1, audioPath, duration, audioSize),
                new AudioAsset(2, audioPath, duration, audioSize)
        );

        FfmpegVideoRenderer renderer = new FfmpegVideoRenderer(
                "C:/ffmpeg/bin/ffmpeg.exe",
                600,
                1920,
                1080,
                30,
                23,
                "veryfast",
                "128k"
        );
        
     // Configure background music for this test.
     // The renderer is manually constructed, so Spring @Value injection
     // does not happen automatically.
     ReflectionTestUtils.setField(
         renderer,
         "backgroundMusic",
         Path.of("assets/music/ambient-background.wav")
             .toAbsolutePath()
             .toString()
     );

     ReflectionTestUtils.setField(renderer, "musicVolume", 0.12);
     ReflectionTestUtils.setField(renderer, "musicFadeSeconds", 2.0);

     Path outputDirectory =
    		    Path.of("output/media/multi-scene-music-test")
    		        .toAbsolutePath()
    		        .normalize();

        Path finalVideo = renderer.renderFinalVideo(
                images,
                audios,
                outputDirectory
        );

        assertTrue(Files.isRegularFile(finalVideo),
                "Final video was not generated");

        assertTrue(Files.size(finalVideo) > 0,
                "Final video is empty");

        System.out.println("Multi-scene video generated: " + finalVideo);
    }
}
