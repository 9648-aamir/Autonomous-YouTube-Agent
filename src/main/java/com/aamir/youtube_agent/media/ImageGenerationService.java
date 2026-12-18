
package com.aamir.youtube_agent.media;

import com.aamir.youtube_agent.brain.ContentBrainService.Scene;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Base64;
import java.util.Map;

@Service
public class ImageGenerationService {

    private static final Logger logger =
            LoggerFactory.getLogger(ImageGenerationService.class);

    private static final String API_URL =
            "https://api.cloudflare.com/client/v4/accounts/";

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;

    private final String accountId;
    private final String apiToken;
    private final String model;
    private final String styleSuffix;

    private final Path outputDirectory;
    private final Path usageFile;

    private final int maxImagesPerDay;
    private final int inferenceSteps;
    private final int maxRetries;

    public ImageGenerationService(
            ObjectMapper objectMapper,

            @Value("${media.cloudflare.account-id}") String accountId,
            @Value("${media.cloudflare.api-token}") String apiToken,
            @Value("${media.cloudflare.model:@cf/black-forest-labs/flux-1-schnell}") String model,

            @Value("${media.image.output-directory:./output/images}") String outputDirectory,
            @Value("${media.image.usage-file:./data/image-usage.json}") String usageFile,

            @Value("${media.image.max-images-per-day:10}") int maxImagesPerDay,
            @Value("${media.cloudflare.steps:4}") int inferenceSteps,
            @Value("${media.cloudflare.max-retries:2}") int maxRetries,

            @Value("${media.image.style-suffix:cinematic photography, highly detailed, realistic lighting, professional composition, 16:9 landscape composition}") String styleSuffix) {

        this.objectMapper = objectMapper;

        this.accountId = accountId;
        this.apiToken = apiToken;
        this.model = model;
        this.styleSuffix = styleSuffix;

        this.outputDirectory =
                Paths.get(outputDirectory).toAbsolutePath().normalize();

        this.usageFile =
                Paths.get(usageFile).toAbsolutePath().normalize();

        this.maxImagesPerDay = maxImagesPerDay;
        this.inferenceSteps = inferenceSteps;
        this.maxRetries = maxRetries;

        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(30))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    /**
     * Generates one image for one video scene.
     */

public synchronized ImageAsset generateImage(
        Scene scene,
        Path jobDirectory)
        throws IOException, InterruptedException {

    validateConfiguration();
    validateScene(scene);

    Path normalizedJobDirectory =
            jobDirectory.toAbsolutePath().normalize();

    Files.createDirectories(normalizedJobDirectory);

    checkDailyLimit();

    String prompt = buildPrompt(scene);

    // Step 1: Generate image from Cloudflare
    byte[] imageBytes = requestImage(prompt);

    // Step 2: Validate generated image
    validateImage(imageBytes);

    // Step 3: Determine image extension after receiving image bytes
    String extension = getImageExtension(imageBytes);

    Path outputFile = normalizedJobDirectory.resolve(
            String.format("scene-%03d%s", scene.index(), extension)
    ).normalize();

    // Step 4: Validate output path
    if (!outputFile.startsWith(normalizedJobDirectory)) {
        throw new IOException("Invalid image output path");
    }

    if (Files.exists(outputFile)) {
        throw new IOException(
                "Image already exists for scene " + scene.index()
        );
    }

    // Step 5: Save image using a temporary file
    Path temporaryFile = Files.createTempFile(
            normalizedJobDirectory,
            "image-",
            ".tmp"
    );

    try {
        Files.write(temporaryFile, imageBytes);

        moveAtomically(temporaryFile, outputFile);

        // Count only successfully saved images
        incrementDailyUsage();

        logger.info(
                "Generated image for scene {}: {} bytes",
                scene.index(),
                imageBytes.length
        );

        return new ImageAsset(
                scene.index(),
                outputFile,
                prompt,
                imageBytes.length
        );

    } finally {
        Files.deleteIfExists(temporaryFile);
    }
}

    /**
     * Calls Cloudflare Workers AI.
     */
    private byte[] requestImage(String prompt)
            throws IOException, InterruptedException {

        String endpoint = API_URL
                + accountId
                + "/ai/run/"
                + model;

        Map<String, Object> requestBody = Map.of(
                "prompt", prompt,
                "steps", inferenceSteps
        );

        String jsonBody = objectMapper.writeValueAsString(requestBody);

        IOException lastException = null;

        for (int attempt = 1; attempt <= maxRetries + 1; attempt++) {

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(endpoint))
                    .timeout(Duration.ofMinutes(3))
                    .header("Authorization", "Bearer " + apiToken)
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                    .build();

            HttpResponse<String> response = httpClient.send(
                    request,
                    HttpResponse.BodyHandlers.ofString()
            );

            int status = response.statusCode();

            if (status >= 200 && status < 300) {

                JsonNode root = objectMapper.readTree(response.body());

                if (!root.path("success").asBoolean(false)) {
                    throw new IOException(
                            "Cloudflare image generation failed: "
                                    + extractApiError(root)
                    );
                }

                JsonNode imageNode = root.path("result").path("image");

                if (!imageNode.isTextual() ||
                        imageNode.asText().isBlank()) {

                    throw new IOException(
                            "Cloudflare response did not contain result.image"
                    );
                }

                try {
                    return Base64.getDecoder().decode(imageNode.asText());

                } catch (IllegalArgumentException exception) {
                    throw new IOException(
                            "Cloudflare returned invalid Base64 image data",
                            exception
                    );
                }
            }

            String error = response.body();

            // Do not retry authentication, permission or invalid-request errors.
            if (status == 400 || status == 401 ||
                    status == 403 || status == 404) {

                throw new IOException(
                        "Cloudflare API rejected the request. HTTP "
                                + status + ": " + safeError(error)
                );
            }

            lastException = new IOException(
                    "Cloudflare API HTTP " + status + ": "
                            + safeError(error)
            );

            if (status != 429 && status < 500) {
                throw lastException;
            }

            if (attempt <= maxRetries) {
                long waitMillis = Math.min(30_000L, attempt * 5_000L);
                Thread.sleep(waitMillis);
            }
        }

        throw lastException != null
                ? lastException
                : new IOException("Image generation failed");
    }

    /**
     * Adds a consistent visual style to each scene prompt.
     */
    private String buildPrompt(Scene scene) {

        String visualPrompt = scene.visualPrompt().trim();

        String negativePrompt = scene.negativePrompt() == null
                ? ""
                : scene.negativePrompt().trim();

        StringBuilder combined = new StringBuilder(visualPrompt);

        if (!negativePrompt.isBlank()) {
            combined.append(". Avoid: ").append(negativePrompt);
        }

        combined.append(". ").append(styleSuffix);

        if (combined.length() > 2048) {
            throw new IllegalArgumentException(
                    "Image prompt exceeds Cloudflare's 2048-character limit"
            );
        }

        return combined.toString();
    }

    /**
     * Validates Cloudflare and local image configuration.
     */
    private void validateConfiguration() throws IOException {

        if (accountId == null || accountId.isBlank()) {
            throw new IllegalStateException(
                    "Cloudflare account ID is missing"
            );
        }

        if (apiToken == null || apiToken.isBlank()) {
            throw new IllegalStateException(
                    "Cloudflare API token is missing"
            );
        }

        if (model == null || !model.startsWith("@cf/")) {
            throw new IllegalStateException(
                    "Invalid Cloudflare Workers AI model ID"
            );
        }

        if (maxImagesPerDay <= 0) {
            throw new IllegalStateException(
                    "Daily image limit must be greater than zero"
            );
        }

        if (inferenceSteps < 1 || inferenceSteps > 8) {
            throw new IllegalStateException(
                    "FLUX.1 Schnell supports at most 8 steps"
            );
        }

        if (maxRetries < 0 || maxRetries > 5) {
            throw new IllegalStateException(
                    "Retry count must be between 0 and 5"
            );
        }

        Files.createDirectories(outputDirectory);
        Files.createDirectories(usageFile.getParent());
    }

    private void validateScene(Scene scene) {

        if (scene == null) {
            throw new IllegalArgumentException("Scene cannot be null");
        }

        if (scene.index() < 1) {
            throw new IllegalArgumentException(
                    "Scene index must start at 1"
            );
        }

        if (scene.visualPrompt() == null ||
                scene.visualPrompt().isBlank()) {

            throw new IllegalArgumentException(
                    "Scene visual prompt cannot be empty"
            );
        }
    }

    /**
     * Enforces a conservative local daily image-count limit.
     */
    private void checkDailyLimit() throws IOException {

        Usage usage = readUsage();

        if (usage.count() >= maxImagesPerDay) {
            throw new IOException(
                    "Daily image limit reached: "
                            + maxImagesPerDay
                            + ". Try again after the daily reset."
            );
        }
    }

    private void incrementDailyUsage() throws IOException {

        Usage current = readUsage();

        Usage updated = new Usage(
                LocalDate.now(),
                current.count() + 1
        );

        Path parent = usageFile.getParent();

        Files.createDirectories(parent);

        Path temporary = Files.createTempFile(
                parent,
                "image-usage-",
                ".tmp"
        );

        try {

            objectMapper.writeValue(
                    temporary.toFile(),
                    updated
            );

            moveAtomically(temporary, usageFile);

        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private Usage readUsage() throws IOException {

        if (!Files.exists(usageFile)) {
            return new Usage(LocalDate.now(), 0);
        }

        Usage usage = objectMapper.readValue(
                usageFile.toFile(),
                Usage.class
        );

        if (!LocalDate.now().equals(usage.date())) {
            return new Usage(LocalDate.now(), 0);
        }

        return usage;
    }

    /**
     * Checks that the response contains JPEG or PNG image data.
     */
    private void validateImage(byte[] bytes) throws IOException {

        if (bytes == null || bytes.length < 8) {
            throw new IOException("Generated image is empty or too small");
        }

        boolean jpeg = bytes.length >= 3
                && (bytes[0] & 0xFF) == 0xFF
                && (bytes[1] & 0xFF) == 0xD8
                && (bytes[2] & 0xFF) == 0xFF;

        boolean png = bytes.length >= 8
                && (bytes[0] & 0xFF) == 0x89
                && bytes[1] == 0x50
                && bytes[2] == 0x4E
                && bytes[3] == 0x47;

        if (!jpeg && !png) {
            throw new IOException(
                    "Cloudflare response is not a valid JPEG or PNG image"
            );
        }
    }

    private String extractApiError(JsonNode root) {

        JsonNode errors = root.path("errors");

        if (errors.isArray() && !errors.isEmpty()) {
            return errors.get(0).path("message").asText(
                    "Unknown API error"
            );
        }

        return "Unknown Cloudflare API error";
    }

    private String safeError(String body) {

        if (body == null || body.isBlank()) {
            return "No error details returned";
        }

        return body.length() > 1000
                ? body.substring(0, 1000)
                : body;
    }

    private void moveAtomically(Path source, Path destination)
            throws IOException {

        try {
            Files.move(
                    source,
                    destination,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
            );

        } catch (AtomicMoveNotSupportedException exception) {

            Files.move(
                    source,
                    destination,
                    StandardCopyOption.REPLACE_EXISTING
            );
        }
    }

    public record ImageAsset(
            int sceneIndex,
            Path imagePath,
            String prompt,
            long fileSizeBytes
    ) {
    }

    private record Usage(
            LocalDate date,
            int count
    ) {
    }
    
    private String getImageExtension(byte[] bytes) {

        boolean png = bytes.length >= 8
                && (bytes[0] & 0xFF) == 0x89
                && bytes[1] == 0x50
                && bytes[2] == 0x4E
                && bytes[3] == 0x47;

        return png ? ".png" : ".jpg";
    }
    
}
