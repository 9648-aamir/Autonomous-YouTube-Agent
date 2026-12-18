
package com.aamir.youtube_agent.media;

import com.aamir.youtube_agent.brain.ContentBrainService.Scene;
import com.aamir.youtube_agent.brain.ContentBrainService.VideoPlan;
import com.aamir.youtube_agent.media.ImageGenerationService.ImageAsset;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.UnsupportedAudioFileException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Service
public class MediaFactoryService {

    private static final Logger logger =
            LoggerFactory.getLogger(MediaFactoryService.class);

    private final String pythonExecutable;
    private final Path voiceModelPath;
    private final Path outputDirectory;
    private final long processTimeoutSeconds;

    private final ImageGenerationService imageGenerationService;
    
    private final FfmpegVideoRenderer ffmpegVideoRenderer;


    
    public MediaFactoryService(
            FfmpegVideoRenderer ffmpegVideoRenderer,
            ImageGenerationService imageGenerationService,

            @Value("${media.piper.python-executable}")
            String pythonExecutable,

            @Value("${media.piper.voice-model}")
            String voiceModelPath,

            @Value("${media.output-directory:./output/media}")
            String outputDirectory,

            @Value("${media.piper.timeout-seconds:180}")
            long processTimeoutSeconds) {

        this.ffmpegVideoRenderer = ffmpegVideoRenderer;
        this.imageGenerationService = imageGenerationService;
        this.pythonExecutable = pythonExecutable;

        this.voiceModelPath =
                Paths.get(voiceModelPath).toAbsolutePath().normalize();

        this.outputDirectory =
                Paths.get(outputDirectory).toAbsolutePath().normalize();

        this.processTimeoutSeconds = processTimeoutSeconds;
    }

    /**
     * Generates image and narration audio for every scene.
     */
    public GeneratedMedia generateMedia(VideoPlan videoPlan)
            throws IOException, InterruptedException {

        validateConfiguration(videoPlan);

        String jobId = createJobId();

        Path jobDirectory = outputDirectory.resolve(jobId);

        Files.createDirectories(jobDirectory);

        List<AudioAsset> audioAssets = new ArrayList<>();
        List<ImageAsset> imageAssets = new ArrayList<>();

        try {

            List<Scene> scenes = videoPlan.scenes();

            Set<Integer> sceneIndexes = new HashSet<>();

            for (int i = 0; i < scenes.size(); i++) {

                Scene scene = scenes.get(i);

                validateScene(scene);

                if (!sceneIndexes.add(scene.index())) {
                    throw new IllegalArgumentException(
                            "Duplicate scene index: " + scene.index()
                    );
                }

                logger.info(
                        "Generating media for scene {} of {}",
                        i + 1,
                        scenes.size()
                );

                // 1. Generate the scene image using Cloudflare FLUX.
                ImageAsset imageAsset =
                        imageGenerationService.generateImage(
                                scene,
                                jobDirectory
                        );

                imageAssets.add(imageAsset);

                logger.info(
                        "Scene {} image generated: {}",
                        scene.index(),
                        imageAsset.imagePath()
                );

                // 2. Generate narration audio using Piper.
                AudioAsset audioAsset =
                        generateSceneAudio(scene, jobDirectory);

                audioAssets.add(audioAsset);

                logger.info(
                        "Scene {} audio generated: {}",
                        scene.index(),
                        audioAsset.audioPath()
                );
            }

            logger.info(
                    "Media generation completed. Job ID: {}. Images: {}. Audio: {}",
                    jobId,
                    imageAssets.size(),
                    audioAssets.size()
            );

            Path finalVideo =
                    ffmpegVideoRenderer.renderFinalVideo(
                            imageAssets,
                            audioAssets,
                            jobDirectory
                    );

            return new GeneratedMedia(
                    jobId,
                    videoPlan.title(),
                    jobDirectory,
                    List.copyOf(imageAssets),
                    List.copyOf(audioAssets),
                    finalVideo
            );

        } catch (IOException | InterruptedException | RuntimeException exception) {

            cleanupDirectory(jobDirectory);

            if (exception instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }

            throw exception;
        }
    }

    /**
     * Generates WAV narration for one scene.
     */
    private AudioAsset generateSceneAudio(
            Scene scene,
            Path jobDirectory)
            throws IOException, InterruptedException {

        String fileName = String.format(
                "scene-%03d.wav",
                scene.index()
        );

        Path audioFile = jobDirectory.resolve(fileName);

        Path logFile = Files.createTempFile(
                jobDirectory,
                "piper-",
                ".log"
        );

        List<String> command = List.of(
                pythonExecutable,
                "-m",
                "piper",
                "-m",
                voiceModelPath.toString(),
                "-f",
                audioFile.toString(),
                "--",
                scene.narration()
        );

        Process process = null;

        try {

            ProcessBuilder processBuilder =
                    new ProcessBuilder(command);

            processBuilder.redirectErrorStream(true);
            processBuilder.redirectOutput(logFile.toFile());

            process = processBuilder.start();

            boolean completed = process.waitFor(
                    processTimeoutSeconds,
                    TimeUnit.SECONDS
            );

            if (!completed) {

                process.destroyForcibly();
                process.waitFor();

                throw new IOException(
                        "Piper TTS timed out for scene " + scene.index()
                );
            }

            if (process.exitValue() != 0) {

                String errorOutput = Files.readString(logFile);

                throw new IOException(
                        "Piper TTS failed for scene "
                                + scene.index()
                                + ". Details: "
                                + errorOutput
                );
            }

            if (!Files.exists(audioFile) ||
                    Files.size(audioFile) == 0) {

                throw new IOException(
                        "Piper did not generate audio for scene "
                                + scene.index()
                );
            }

            double durationSeconds = getAudioDuration(audioFile);

            return new AudioAsset(
                    scene.index(),
                    audioFile,
                    durationSeconds,
                    Files.size(audioFile)
            );

        } catch (IOException | InterruptedException exception) {

            Files.deleteIfExists(audioFile);

            if (exception instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }

            throw exception;

        } finally {

            if (process != null && process.isAlive()) {
                process.destroyForcibly();
            }

            Files.deleteIfExists(logFile);
        }
    }

    /**
     * Reads actual duration from the WAV file.
     */
    private double getAudioDuration(Path audioFile)
            throws IOException {

        try (var audioInputStream =
                     AudioSystem.getAudioInputStream(audioFile.toFile())) {

            var format = audioInputStream.getFormat();

            long frameLength = audioInputStream.getFrameLength();

            float frameRate = format.getFrameRate();

            if (frameLength <= 0 || frameRate <= 0) {
                throw new IOException(
                        "Unable to determine audio duration: " + audioFile
                );
            }

            return frameLength / (double) frameRate;

        } catch (UnsupportedAudioFileException exception) {

            throw new IOException(
                    "Unsupported audio format: " + audioFile,
                    exception
            );
        }
    }

    /**
     * Validates project and Piper configuration.
     */
    private void validateConfiguration(VideoPlan videoPlan)
            throws IOException {

        if (videoPlan == null) {
            throw new IllegalArgumentException(
                    "Video plan cannot be null"
            );
        }

        if (videoPlan.scenes() == null ||
                videoPlan.scenes().isEmpty()) {

            throw new IllegalArgumentException(
                    "Video plan must contain at least one scene"
            );
        }

        if (pythonExecutable == null ||
                pythonExecutable.isBlank()) {

            throw new IllegalStateException(
                    "Python executable is not configured"
            );
        }

        if (!Files.isRegularFile(voiceModelPath)) {
            throw new IOException(
                    "Piper voice model not found: " + voiceModelPath
            );
        }

        if (processTimeoutSeconds <= 0) {
            throw new IllegalStateException(
                    "Piper timeout must be greater than zero"
            );
        }

        Files.createDirectories(outputDirectory);
    }

    /**
     * Validates individual scene data.
     */
    private void validateScene(Scene scene) {

        if (scene == null) {
            throw new IllegalArgumentException(
                    "Video plan contains a null scene"
            );
        }

        if (scene.index() < 1) {
            throw new IllegalArgumentException(
                    "Scene index must start at 1"
            );
        }

        if (scene.narration() == null ||
                scene.narration().isBlank()) {

            throw new IllegalArgumentException(
                    "Scene narration cannot be empty: " + scene.index()
            );
        }

        if (scene.visualPrompt() == null ||
                scene.visualPrompt().isBlank()) {

            throw new IllegalArgumentException(
                    "Scene visual prompt cannot be empty: " + scene.index()
            );
        }
    }

    private String createJobId() {

        String timestamp = LocalDateTime.now().format(
                DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
        );

        return timestamp + "-"
                + UUID.randomUUID().toString().substring(0, 8);
    }

    /**
     * Removes files created by a failed job.
     */
    private void cleanupDirectory(Path directory) {

        if (!Files.exists(directory)) {
            return;
        }

        try (var paths = Files.walk(directory)) {

            paths.sorted(Comparator.reverseOrder())
                    .forEach(path -> {

                        try {
                            Files.deleteIfExists(path);

                        } catch (IOException exception) {

                            logger.warn(
                                    "Could not delete temporary file: {}",
                                    path,
                                    exception
                            );
                        }
                    });

        } catch (IOException exception) {

            logger.warn(
                    "Could not clean media directory: {}",
                    directory,
                    exception
            );
        }
    }

    public record AudioAsset(
            int sceneIndex,
            Path audioPath,
            double durationSeconds,
            long fileSizeBytes) {
    }

    public record GeneratedMedia(
            String jobId,
            String videoTitle,
            Path outputDirectory,
            List<ImageAsset> imageAssets,
            List<AudioAsset> audioAssets,
            Path finalVideoPath) {
    }
}
