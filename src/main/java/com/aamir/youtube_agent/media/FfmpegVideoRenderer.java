package com.aamir.youtube_agent.media;

import com.aamir.youtube_agent.media.ImageGenerationService.ImageAsset;
import com.aamir.youtube_agent.media.MediaFactoryService.AudioAsset;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

@Service
public class FfmpegVideoRenderer {
    private static final Logger logger = LoggerFactory.getLogger(FfmpegVideoRenderer.class);

    private final String ffmpegExecutable;
    private final long timeoutSeconds;
    private final int width, height, fps, crf;
    private final String preset, audioBitrate;

    // Field injection preserves the existing constructor used by the integration test.
//    @Value("${media.video.transition:fade}")
//    private String transition;
//    @Value("${media.video.transition-duration:0.8}")
//    private double transitionDuration;
//    @Value("${media.video.background-music:}")
//    private String backgroundMusic;
//    @Value("${media.video.music-volume:0.12}")
//    private double musicVolume;
//    @Value("${media.video.music-fade-seconds:2}")
//    private double musicFadeSeconds;
    
    @Value("${media.video.transition:fade}")
    private String transition = "fade";

    @Value("${media.video.transition-duration:0.8}")
    private double transitionDuration = 0.8;

    @Value("${media.video.background-music:}")
    private String backgroundMusic = "";

    @Value("${media.video.music-volume:0.12}")
    private double musicVolume = 0.12;

    @Value("${media.video.music-fade-seconds:2}")
    private double musicFadeSeconds = 2.0;

    public FfmpegVideoRenderer(
            @Value("${media.ffmpeg.executable}") String ffmpegExecutable,
            @Value("${media.ffmpeg.timeout-seconds:600}") long timeoutSeconds,
            @Value("${media.video.width:1920}") int width,
            @Value("${media.video.height:1080}") int height,
            @Value("${media.video.fps:30}") int fps,
            @Value("${media.video.crf:23}") int crf,
            @Value("${media.video.preset:veryfast}") String preset,
            @Value("${media.video.audio-bitrate:128k}") String audioBitrate) {
        this.ffmpegExecutable = ffmpegExecutable;
        this.timeoutSeconds = timeoutSeconds;
        this.width = width;
        this.height = height;
        this.fps = fps;
        this.crf = crf;
        this.preset = preset;
        this.audioBitrate = audioBitrate;
    }

    public Path renderFinalVideo(List<ImageAsset> images, List<AudioAsset> audios,
                                 Path outputDirectory) throws IOException, InterruptedException {
        validateInputs(images, audios);
        Files.createDirectories(outputDirectory);
        Path segmentsDir = outputDirectory.resolve("segments");
        Files.createDirectories(segmentsDir);
        Path finalVideo = outputDirectory.resolve("final-video.mp4");

        try {
            List<Path> segments = new ArrayList<>();
            List<Double> durations = new ArrayList<>();
            for (int i = 0; i < images.size(); i++) {
                ImageAsset image = images.get(i);
                AudioAsset audio = audios.get(i);
                if (image.sceneIndex() != audio.sceneIndex()) {
                    throw new IllegalArgumentException("Image/audio scene mismatch: "
                            + image.sceneIndex() + " / " + audio.sceneIndex());
                }
                Path segment = segmentsDir.resolve(
                        String.format(Locale.ROOT, "scene-%03d.mp4", image.sceneIndex()));
                int frames = renderScene(image, audio, segment);
                segments.add(segment);
                durations.add(frames / (double) fps);
                logger.info("Rendered scene {} video clip: {}", image.sceneIndex(), segment);
            }
            double fade = effectiveTransition(durations);
            renderComposition(segments, audios, durations, fade, finalVideo);
            validateVideo(finalVideo);
            logger.info("Final video created: {}", finalVideo);
            return finalVideo;
        } finally {
            deleteDirectory(segmentsDir);
        }
    }

    private int renderScene(ImageAsset image, AudioAsset audio, Path output)
            throws IOException, InterruptedException {
        if (!Files.isRegularFile(image.imagePath()))
            throw new IOException("Scene image not found: " + image.imagePath());
        if (!Files.isRegularFile(audio.audioPath()))
            throw new IOException("Scene audio not found: " + audio.audioPath());
        if (audio.durationSeconds() <= 0)
            throw new IOException("Invalid audio duration for scene " + audio.sceneIndex());

        int frames = Math.max(1, (int) Math.ceil(audio.durationSeconds() * fps));
        String vf = "scale=" + width + ":" + height
                + ":force_original_aspect_ratio=increase,crop=" + width + ":" + height
                + ",zoompan=z='min(zoom+0.0005,1.08)':d=" + frames
                + ":s=" + width + "x" + height + ":fps=" + fps
                + ",setsar=1,format=yuv420p";
        List<String> cmd = List.of(ffmpegExecutable, "-y", "-hide_banner", "-loglevel", "error",
                "-loop", "1", "-framerate", String.valueOf(fps), "-i", image.imagePath().toString(),
                "-vf", vf, "-frames:v", String.valueOf(frames), "-an",
                "-c:v", "libx264", "-preset", preset, "-crf", String.valueOf(crf),
                "-pix_fmt", "yuv420p", "-r", String.valueOf(fps),
                "-movflags", "+faststart", output.toString());
        execute(cmd, output);
        return frames;
    }

    private void renderComposition(List<Path> clips, List<AudioAsset> audios,
                                   List<Double> durations, double fade, Path output)
            throws IOException, InterruptedException {
        int n = clips.size();
        List<String> cmd = new ArrayList<>();
        cmd.addAll(List.of(ffmpegExecutable, "-y", "-hide_banner", "-loglevel", "error"));
        for (Path clip : clips) cmd.addAll(List.of("-i", clip.toString()));
        for (AudioAsset audio : audios) cmd.addAll(List.of("-i", audio.audioPath().toString()));

        boolean music = configuredMusicExists();
        int musicInput = n * 2;
        if (music) cmd.addAll(List.of("-stream_loop", "-1", "-i", backgroundMusic.trim()));

        List<String> graph = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            graph.add("[" + i + ":v]fps=" + fps + ",scale=" + width + ":" + height
                    + ",setsar=1,format=yuv420p,settb=AVTB,setpts=PTS-STARTPTS[v" + i + "]");
            graph.add("[" + (n + i) + ":a]aresample=44100,aformat=sample_fmts=fltp:"
                    + "sample_rates=44100:channel_layouts=stereo,asetpts=PTS-STARTPTS[a" + i + "]");
        }

        String videoLabel = "v0";
        String audioLabel = "a0";
        if (fade > 0 && n > 1) {
            for (int i = 1; i < n; i++) {
                double offset = 0;
                for (int j = 0; j < i; j++) offset += durations.get(j);
                offset -= fade * i;
                String next = "vx" + i;
                graph.add("[" + videoLabel + "][v" + i + "]xfade=transition=" + transition.trim()
                        + ":duration=" + sec(fade) + ":offset=" + sec(Math.max(0, offset))
                        + "[" + next + "]");
                videoLabel = next;
            }
            for (int i = 1; i < n; i++) {
                String next = "ax" + i;
                graph.add("[" + audioLabel + "][a" + i + "]acrossfade=d=" + sec(fade)
                        + ":c1=tri:c2=tri[" + next + "]");
                audioLabel = next;
            }
        } else if (n > 1) {
            StringBuilder videoConcat = new StringBuilder();
            StringBuilder audioConcat = new StringBuilder();
            for (int i = 0; i < n; i++) {
                videoConcat.append("[v").append(i).append("]");
                audioConcat.append("[a").append(i).append("]");
            }
            graph.add(videoConcat + "concat=n=" + n + ":v=1:a=0[vout]");
            graph.add(audioConcat + "concat=n=" + n + ":v=0:a=1[aout]");
            videoLabel = "vout";
            audioLabel = "aout";
        }

        double total = durations.stream().mapToDouble(Double::doubleValue).sum()
                - fade * Math.max(0, n - 1);
        total = Math.max(0.1, total);
        if (music) {
            double volume = Math.max(0, Math.min(1, musicVolume));
            double fadeIn = Math.min(Math.max(0, musicFadeSeconds), total / 2);
            double fadeOutStart = Math.max(0, total - fadeIn);
            graph.add("[" + musicInput + ":a]aresample=44100,aformat=sample_fmts=fltp:"
                    + "sample_rates=44100:channel_layouts=stereo,volume=" + sec(volume)
                    + ",afade=t=in:st=0:d=" + sec(fadeIn)
                    + ",afade=t=out:st=" + sec(fadeOutStart) + ":d=" + sec(fadeIn) + "[music]");
            graph.add("[" + audioLabel + "][music]amix=inputs=2:duration=first:"
                    + "dropout_transition=0[aout]");
            audioLabel = "aout";
        }

        cmd.addAll(List.of("-filter_complex", String.join(";", graph),
                "-map", "[" + videoLabel + "]", "-map", "[" + audioLabel + "]",
                "-c:v", "libx264", "-preset", preset, "-crf", String.valueOf(crf),
                "-pix_fmt", "yuv420p", "-r", String.valueOf(fps),
                "-c:a", "aac", "-b:a", audioBitrate, "-ar", "44100",
                "-t", sec(total), "-movflags", "+faststart", output.toString()));
        execute(cmd, output);
    }

    private double effectiveTransition(List<Double> durations) {
        if (durations.size() < 2 || transition == null || transition.isBlank()) return 0;
        List<String> allowed = List.of("fade", "wipeleft", "wiperight", "slideleft",
                "slideright", "circleopen", "circleclose", "dissolve");
        if (!allowed.contains(transition.trim().toLowerCase(Locale.ROOT)))
            throw new IllegalStateException("Unsupported FFmpeg transition: " + transition);
        if (transitionDuration <= 0) return 0;
        double shortest = durations.stream().mapToDouble(Double::doubleValue).min().orElse(0);
        return Math.min(transitionDuration, shortest * 0.5);
    }

    private boolean configuredMusicExists() throws IOException {
        if (backgroundMusic == null || backgroundMusic.isBlank()) return false;
        Path music = Path.of(backgroundMusic.trim()).toAbsolutePath().normalize();
        if (!Files.isRegularFile(music))
            throw new IOException("Configured background music file does not exist: " + music);
        return true;
    }

    private String sec(double value) { return String.format(Locale.ROOT, "%.3f", value); }

    private void execute(List<String> command, Path expectedOutput)
            throws IOException, InterruptedException {
        Path log = Files.createTempFile(expectedOutput.getParent(), "ffmpeg-", ".log");
        Process process = null;
        try {
            ProcessBuilder builder = new ProcessBuilder(command);
            builder.redirectErrorStream(true);
            builder.redirectOutput(log.toFile());
            process = builder.start();
            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                process.waitFor();
                throw new IOException("FFmpeg timed out after " + timeoutSeconds + " seconds");
            }
            if (process.exitValue() != 0)
                throw new IOException("FFmpeg failed. Details: " + Files.readString(log));
            if (!Files.isRegularFile(expectedOutput) || Files.size(expectedOutput) == 0)
                throw new IOException("FFmpeg did not generate output: " + expectedOutput);
        } catch (InterruptedException e) {
            if (process != null && process.isAlive()) process.destroyForcibly();
            Thread.currentThread().interrupt();
            throw e;
        } finally {
            if (process != null && process.isAlive()) process.destroyForcibly();
            Files.deleteIfExists(log);
        }
    }

    private void validateInputs(List<ImageAsset> images, List<AudioAsset> audios) {
        if (images == null || images.isEmpty()) throw new IllegalArgumentException("No scene images provided");
        if (audios == null || audios.isEmpty()) throw new IllegalArgumentException("No scene audio provided");
        if (images.size() != audios.size()) throw new IllegalArgumentException("Image and audio counts do not match");
        if (ffmpegExecutable == null || ffmpegExecutable.isBlank() || timeoutSeconds <= 0
                || width <= 0 || height <= 0 || fps <= 0 || crf < 0 || crf > 51
                || preset == null || preset.isBlank() || audioBitrate == null || audioBitrate.isBlank())
            throw new IllegalStateException("Invalid FFmpeg video configuration");
        for (int i = 0; i < images.size(); i++) {
            if (images.get(i) == null || audios.get(i) == null)
                throw new IllegalArgumentException("Null image or audio asset at position " + i);
            if (i > 0 && (images.get(i).sceneIndex() <= images.get(i - 1).sceneIndex()
                    || audios.get(i).sceneIndex() <= audios.get(i - 1).sceneIndex()))
                throw new IllegalArgumentException("Scene assets must be ordered by ascending scene index");
        }
    }

    private void validateVideo(Path video) throws IOException {
        if (!Files.isRegularFile(video) || Files.size(video) < 12)
            throw new IOException("Final MP4 is missing, empty, or invalid: " + video);
        byte[] header = new byte[12];
        try (var in = Files.newInputStream(video)) {
            if (in.read(header) != header.length || header[4] != 'f' || header[5] != 't'
                    || header[6] != 'y' || header[7] != 'p')
                throw new IOException("Output does not appear to be a valid MP4: " + video);
        }
    }

    private void deleteDirectory(Path directory) {
        if (!Files.exists(directory)) return;
        try (var paths = Files.walk(directory)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try { Files.deleteIfExists(path); }
                catch (IOException e) { logger.warn("Could not delete temporary file: {}", path, e); }
            });
        } catch (IOException e) {
            logger.warn("Could not clean temporary directory: {}", directory, e);
        }
    }
}
