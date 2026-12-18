
package com.aamir.youtube_agent.media;

import com.aamir.youtube_agent.brain.ContentBrainService.Scene;
import com.aamir.youtube_agent.brain.ContentBrainService.VideoPlan;
import com.aamir.youtube_agent.media.ImageGenerationService.ImageAsset;
import com.aamir.youtube_agent.media.MediaFactoryService.AudioAsset;
import com.aamir.youtube_agent.media.MediaFactoryService.GeneratedMedia;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class MediaFactoryIntegrationTest {

    @Test
    void shouldGenerateOneSceneImageAndAudio() throws Exception {

        // 1. Read Cloudflare credentials from environment variables.
        String accountId = System.getenv("CLOUDFLARE_ACCOUNT_ID");
        String apiToken = System.getenv("CLOUDFLARE_API_TOKEN");

        assertNotNull(accountId, "Cloudflare account ID is missing");
        assertNotNull(apiToken, "Cloudflare API token is missing");

        assertFalse(accountId.isBlank(), "Cloudflare account ID is empty");
        assertFalse(apiToken.isBlank(), "Cloudflare API token is empty");

        // 2. Configure image generation.
        ObjectMapper objectMapper =
                new ObjectMapper().findAndRegisterModules();

        ImageGenerationService imageService =
                new ImageGenerationService(
                        objectMapper,
                        accountId,
                        apiToken,
                        "@cf/black-forest-labs/flux-1-schnell",
                        "./output/images",
                        "./data/image-usage.json",
                        10,
                        4,
                        2,
                        "cinematic photography, realistic lighting, "
                                + "professional composition, 16:9 landscape"
                );

        // 3. Configure Piper and media generation.
        FfmpegVideoRenderer videoRenderer =
                new FfmpegVideoRenderer(
                        "C:/ffmpeg/bin/ffmpeg.exe",
                        600,
                        1920,
                        1080,
                        30,
                        23,
                        "veryfast",
                        "128k"
                );

        MediaFactoryService mediaService =
                new MediaFactoryService(
                        videoRenderer,
                        imageService,
                        "C:/Users/aamir/AppData/Local/Programs/Python/Python313/python.exe",
                        "D:/aamir project/YouTube_Agent/models/voices/en_US-lessac-medium.onnx",
                        "./output/media",
                        180
                );

        // 4. Create one test scene.
        Scene scene = new Scene(
                1,
                "Artificial intelligence is changing the way "
                        + "we build and experience technology.",
                5.0,
                "KENBURNS",
                "A cinematic futuristic artificial intelligence "
                        + "robot standing in a modern high-tech city, "
                        + "beautiful architecture and dramatic lighting.",
                "blurry image, distorted anatomy, extra limbs, "
                        + "low resolution, text, watermark",
                "slow push-in",
                "The robot slowly turns its head toward the camera.",
                "curious"
        );

        VideoPlan videoPlan = new VideoPlan(
                "AI Technology Integration Test",
                "Testing image generation and text-to-speech.",
                List.of("AI", "Technology", "Test"),
                "LONG_16_9",
                scene.narration(),
                List.of(scene)
        );

        // 5. Generate image and narration audio.
        System.out.println("Starting one-scene media integration test...");

        GeneratedMedia generatedMedia =
                mediaService.generateMedia(videoPlan);

        // 6. Verify image output.
        assertEquals(1, generatedMedia.imageAssets().size());

        ImageAsset image = generatedMedia.imageAssets().get(0);

        assertEquals(1, image.sceneIndex());
        assertTrue(Files.exists(image.imagePath()));
        assertTrue(Files.size(image.imagePath()) > 0);

        // 7. Verify audio output.
        assertEquals(1, generatedMedia.audioAssets().size());

        AudioAsset audio = generatedMedia.audioAssets().get(0);

        assertEquals(1, audio.sceneIndex());
        assertTrue(Files.exists(audio.audioPath()));
        assertTrue(Files.size(audio.audioPath()) > 0);
        assertTrue(audio.durationSeconds() > 0);

        // 8. Print generated file information.
        System.out.println("==================================");
        System.out.println("MEDIA INTEGRATION TEST SUCCESS");
        System.out.println("Job ID: " + generatedMedia.jobId());
        System.out.println("Image: " + image.imagePath());
        System.out.println("Image size: " + image.fileSizeBytes());
        System.out.println("Audio: " + audio.audioPath());
        System.out.println("Audio duration: " + audio.durationSeconds());
        System.out.println("Output directory: "
                + generatedMedia.outputDirectory());
        System.out.println("==================================");
        
        
        
        assertNotNull(generatedMedia.finalVideoPath());

        assertTrue(
                Files.exists(generatedMedia.finalVideoPath()),
                "Final MP4 video was not generated"
        );

        assertTrue(
                Files.size(generatedMedia.finalVideoPath()) > 0,
                "Final MP4 video is empty"
        );

        System.out.println(
                "Final MP4: " + generatedMedia.finalVideoPath()
        );

        System.out.println(
                "Final MP4 size: "
                        + Files.size(generatedMedia.finalVideoPath())
        );
    }
}
