
package com.aamir.youtube_agent.brain;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import dev.langchain4j.model.chat.ChatModel;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Generates original YouTube video plans and directs narration
 * for neural text-to-speech engines.
 *
 * This service does not render videos or publish content.
 */
public final class ContentBrainService {

    private static final Logger log =
            LoggerFactory.getLogger(ContentBrainService.class);

    private static final int MAX_ATTEMPTS = 3;

    private static final Duration INITIAL_BACKOFF =
            Duration.ofSeconds(2);

    private static final Pattern PAUSE_PATTERN =
            Pattern.compile("\\[pause:(\\d+)ms\\]");

    private static final Set<String> ALLOWED_FORMATS = Set.of(
            "LONG_16_9",
            "SHORT_9_16"
    );

    private static final Set<String> ALLOWED_MOTION_TYPES = Set.of(
            "AI_VIDEO",
            "TALKING_HEAD",
            "KENBURNS"
    );

    private static final Set<String> ALLOWED_CAMERAS = Set.of(
            "slow push-in",
            "pan left",
            "static",
            "handheld"
    );

    private static final Set<String> ALLOWED_EMOTIONS = Set.of(
            "calm",
            "excited",
            "serious",
            "curious"
    );

    private static final Set<String> PLAN_FIELDS = Set.of(
            "title",
            "description",
            "tags",
            "format",
            "speechScript",
            "scenes"
    );

    private static final Set<String> SCENE_FIELDS = Set.of(
            "index",
            "narration",
            "durationSec",
            "motionType",
            "visualPrompt",
            "negativePrompt",
            "cameraMove",
            "characterAction",
            "emotion"
    );

    private static final String SPEECH_DIRECTOR_PROMPT = """
            You are a professional human voiceover director.

            Transform the supplied narration into natural,
            engaging spoken language.

            RULES:

            1. Preserve the original meaning and factual accuracy.
            2. Never invent facts, statistics or claims.
            3. Use natural contractions where appropriate.
            4. Prefer short conversational sentences.
            5. Use rhetorical questions where appropriate.
            6. Avoid robotic or repetitive language.
            7. Add natural pause markers between 150ms and 450ms.
            8. Use [emphasis]word[/emphasis] sparingly.
            9. Avoid excessive exclamation marks.
            10. Write for spoken delivery, not an article.
            11. Make the narration suitable for neural TTS.
            12. Do not add introductions or explanations.
            13. Return only the rewritten narration.
            14. Never imitate a real person's voice or style.

            EXAMPLE:

            Written:
            Artificial intelligence has significantly changed
            the way developers create software.

            Spoken:
            AI is changing the way we build software.
            [pause:300ms] And honestly, we're only getting started.

            Return only the spoken narration.
            """;

    private final ChatModel chatModel;
    private final ObjectMapper objectMapper;

    private final String characterSheetPrompt;
    private final String visualStyleSuffix;
    private final long fixedSeed;

    /**
     * Creates the content brain.
     *
     * @param chatModel local Ollama-backed LangChain4j model
     * @param characterSheetPrompt consistent character description
     * @param visualStyleSuffix consistent visual style
     * @param fixedSeed shared seed for scene generation
     */
    public ContentBrainService(
            ChatModel chatModel,
            String characterSheetPrompt,
            String visualStyleSuffix,
            long fixedSeed
    ) {

        this.chatModel = Objects.requireNonNull(
                chatModel,
                "ChatModel cannot be null"
        );

        this.characterSheetPrompt = requireText(
                characterSheetPrompt,
                "Character sheet"
        );

        this.visualStyleSuffix = requireText(
                visualStyleSuffix,
                "Visual style"
        );

        this.fixedSeed = fixedSeed;

        this.objectMapper = new ObjectMapper()
                .enable(
                        DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES
                )
                .enable(
                        DeserializationFeature.FAIL_ON_TRAILING_TOKENS
                );
    }

    /**
     * Generates a validated video plan and directs narration.
     *
     * @param niche target channel niche
     * @param channelContext channel information
     * @param trends discovered trending topics
     * @param uploadedTopics previously uploaded topics
     * @param format desired video format
     * @return validated video plan
     */
    public VideoPlan generateVideoPlan(
            String niche,
            String channelContext,
            List<String> trends,
            Set<String> uploadedTopics,
            String format
    ) {

        requireText(niche, "Niche");
        requireText(channelContext, "Channel context");

        Objects.requireNonNull(trends, "Trends cannot be null");
        Objects.requireNonNull(
                uploadedTopics,
                "Uploaded topics cannot be null"
        );

        if (!ALLOWED_FORMATS.contains(format)) {
            throw new IllegalArgumentException(
                    "Unsupported video format: " + format
            );
        }

        List<String> filteredTrends = filterUploadedTopics(
                trends,
                uploadedTopics
        );

        if (filteredTrends.isEmpty()) {
            throw new IllegalStateException(
                    "No fresh topics available. All discovered "
                            + "topics have already been uploaded."
            );
        }

        log.info(
                "Fresh topics available: {} out of {}",
                filteredTrends.size(),
                trends.size()
        );

        String prompt = buildPlanPrompt(
                niche,
                channelContext,
                filteredTrends,
                format
        );

        VideoPlan generatedPlan = executeWithRetry(
                "video-plan",
                prompt,
                this::parseAndValidatePlan
        );

        log.info(
                "Video plan generated. Title={}, scenes={}",
                generatedPlan.title(),
                generatedPlan.scenes().size()
        );

        VideoPlan directedPlan = directSpeech(generatedPlan);

        log.info(
                "Speech direction completed for {} scenes",
                directedPlan.scenes().size()
        );

        return directedPlan;
    }

    /**
     * Removes topics already uploaded.
     * Matching is case-insensitive and whitespace-normalized.
     */
    private List<String> filterUploadedTopics(
            List<String> trends,
            Set<String> uploadedTopics
    ) {

        Set<String> normalizedUploadedTopics = new HashSet<>();

        for (String topic : uploadedTopics) {

            if (topic != null && !topic.isBlank()) {
                normalizedUploadedTopics.add(
                        topic.trim().toLowerCase(Locale.ROOT)
                );
            }
        }

        return trends.stream()
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(topic -> !topic.isBlank())
                .filter(topic -> !normalizedUploadedTopics.contains(
                        topic.toLowerCase(Locale.ROOT)
                ))
                .distinct()
                .toList();
    }

    /**
     * Builds the complete video planning prompt.
     */
    private String buildPlanPrompt(
            String niche,
            String channelContext,
            List<String> trends,
            String format
    ) {

        return """
                You are an experienced YouTube content strategist,
                documentary writer and cinematic director.

                Create an ORIGINAL and transformative video.

                CHANNEL NICHE:
                %s

                CHANNEL CONTEXT:
                %s

                AVAILABLE FRESH TOPICS:
                %s

                VIDEO FORMAT:
                %s

                CHARACTER CONSISTENCY:
                %s

                VISUAL STYLE:
                %s

                FIXED RANDOM SEED:
                %d

                CONTENT RULES:

                - Select one strong relevant topic.
                - Never copy another creator's script.
                - Do not invent statistics or factual claims.
                - Make the opening engaging within five seconds.
                - Create a compelling narrative progression.
                - Every scene must have meaningful visual movement.
                - Static-image-only scenes are not allowed.
                - Match narration to its visual scene.
                - Each scene must represent one coherent visual idea.
                - Prefer 3-6 second clips for AI_VIDEO.
                - Use TALKING_HEAD for presenter-led dialogue.
                - Use KENBURNS only as a fallback strategy.
                - Keep characters and environments consistent.
                - Never generate realistic depictions of real people.
                - Never imitate an existing creator.
                - Use original transformative material.

                REALISTIC MOTION:

                Describe natural movement, believable physics,
                camera movement, character actions, facial expression
                and environmental motion.

                Avoid morphing faces, extra fingers, flickering,
                distorted anatomy and unnatural movement.

                Every scene MUST contain a meaningful negativePrompt.

                OUTPUT:

                Return STRICT JSON ONLY.
                No Markdown.
                No code fences.
                No comments.
                No explanations.

                REQUIRED JSON SCHEMA:

                {
                  "title": "string",
                  "description": "string",
                  "tags": ["string"],
                  "format": "LONG_16_9 or SHORT_9_16",
                  "speechScript": "complete narration",
                  "scenes": [
                    {
                      "index": 1,
                      "narration": "scene narration",
                      "durationSec": 5.0,
                      "motionType": "AI_VIDEO",
                      "visualPrompt": "detailed visual prompt",
                      "negativePrompt": "detailed negative prompt",
                      "cameraMove": "slow push-in",
                      "characterAction": "natural action",
                      "emotion": "curious"
                    }
                  ]
                }

                STRICT REQUIREMENTS:

                1. All required fields must exist.
                2. No additional JSON fields.
                3. Scene indexes start at 1 and are sequential.
                4. Every scene must have narration.
                5. Every scene must have a positive duration.
                6. Every scene must have a visual prompt.
                7. Every scene must have a negative prompt.
                8. All enum values must match the schema.
                9. speechScript must contain the complete narration.
                10. Scene narration combined must represent speechScript.
                11. Return at least five scenes.
                12. Use the supplied seed and visual identity.
                13. durationSec is an initial estimate only.
                14. Never include unsupported real-person likenesses.
                """.formatted(
                niche,
                channelContext,
                String.join("\n", trends),
                format,
                characterSheetPrompt,
                visualStyleSuffix,
                fixedSeed
        );
    }

    /**
     * Parses and validates the generated JSON.
     */
    private VideoPlan parseAndValidatePlan(
            String response
    ) throws JsonProcessingException {

        String json = extractJson(response);

        JsonNode root = objectMapper.readTree(json);

        validateObjectFields(
                root,
                PLAN_FIELDS,
                "VideoPlan"
        );

        VideoPlan plan = objectMapper.treeToValue(
                root,
                VideoPlan.class
        );

        validatePlan(plan);

        return plan;
    }

    /**
     * Validates video-plan business rules.
     */
    private void validatePlan(VideoPlan plan) {

        requireText(plan.title(), "Video title");
        requireText(plan.description(), "Description");
        requireText(plan.speechScript(), "Speech script");

        if (!ALLOWED_FORMATS.contains(plan.format())) {
            throw new IllegalArgumentException(
                    "Invalid format: " + plan.format()
            );
        }

        if (plan.tags() == null || plan.tags().isEmpty()) {
            throw new IllegalArgumentException(
                    "At least one tag is required"
            );
        }

        if (plan.tags().stream().anyMatch(
                tag -> tag == null || tag.isBlank()
        )) {
            throw new IllegalArgumentException(
                    "Tags cannot contain blank values"
            );
        }

        if (plan.scenes() == null || plan.scenes().size() < 5) {
            throw new IllegalArgumentException(
                    "A minimum of five scenes is required"
            );
        }

        StringBuilder combinedNarration = new StringBuilder();

        for (int i = 0; i < plan.scenes().size(); i++) {

            Scene scene = plan.scenes().get(i);

            if (scene == null) {
                throw new IllegalArgumentException(
                        "Scene cannot be null at index " + i
                );
            }

            int expectedIndex = i + 1;

            if (scene.index() != expectedIndex) {
                throw new IllegalArgumentException(
                        "Invalid scene index. Expected "
                                + expectedIndex
                );
            }

            requireText(scene.narration(), "Scene narration");
            requireText(scene.visualPrompt(), "Visual prompt");
            requireText(scene.negativePrompt(), "Negative prompt");
            requireText(scene.cameraMove(), "Camera movement");
            requireText(scene.characterAction(), "Character action");
            requireText(scene.emotion(), "Emotion");

            if (!Double.isFinite(scene.durationSec())
                    || scene.durationSec() <= 0) {

                throw new IllegalArgumentException(
                        "Invalid scene duration: " + scene.index()
                );
            }

            if (!ALLOWED_MOTION_TYPES.contains(scene.motionType())) {
                throw new IllegalArgumentException(
                        "Invalid motion type: " + scene.motionType()
                );
            }

            if (!ALLOWED_CAMERAS.contains(scene.cameraMove())) {
                throw new IllegalArgumentException(
                        "Invalid camera movement: " + scene.cameraMove()
                );
            }

            if (!ALLOWED_EMOTIONS.contains(scene.emotion())) {
                throw new IllegalArgumentException(
                        "Invalid emotion: " + scene.emotion()
                );
            }

            if (!scene.visualPrompt().contains(
                    characterSheetPrompt
            )) {
                log.warn(
                        "Scene {} visual prompt does not contain "
                                + "the complete character sheet text",
                        scene.index()
                );
            }

            combinedNarration
                    .append(scene.narration().trim())
                    .append(" ");
        }

        if (!normalizeText(combinedNarration.toString())
                .equals(normalizeText(plan.speechScript()))) {

            throw new IllegalArgumentException(
                    "Scene narration does not match speechScript"
            );
        }
    }

    /**
     * Rewrites narration independently for every scene.
     *
     * Scene boundaries are preserved for independent TTS generation.
     */
    private VideoPlan directSpeech(VideoPlan plan) {

        List<Scene> directedScenes = new ArrayList<>();

        for (Scene scene : plan.scenes()) {

            String prompt = SPEECH_DIRECTOR_PROMPT
                    + "\n\nSCENE NARRATION:\n"
                    + scene.narration();

            String directedNarration = executeWithRetry(
                    "speech-director-scene-" + scene.index(),
                    prompt,
                    this::validateSpeechOutput
            );

            directedScenes.add(
                    new Scene(
                            scene.index(),
                            directedNarration,
                            scene.durationSec(),
                            scene.motionType(),
                            scene.visualPrompt(),
                            scene.negativePrompt(),
                            scene.cameraMove(),
                            scene.characterAction(),
                            scene.emotion()
                    )
            );
        }

        String completeScript = directedScenes.stream()
                .map(Scene::narration)
                .reduce(
                        (first, second) -> first + "\n\n" + second
                )
                .orElseThrow(() -> new IllegalStateException(
                        "Directed narration is empty"
                ));

        return new VideoPlan(
                plan.title(),
                plan.description(),
                plan.tags(),
                plan.format(),
                completeScript,
                directedScenes
        );
    }

    /**
     * Validates SpeechDirector output and pause markers.
     */
    private String validateSpeechOutput(String response) {

        String speech = response == null ? "" : response.trim();

        if (speech.isBlank()) {
            throw new IllegalArgumentException(
                    "SpeechDirector returned empty narration"
            );
        }

        if (speech.startsWith("```")) {
            throw new IllegalArgumentException(
                    "SpeechDirector returned Markdown instead of speech"
            );
        }

        if (speech.length() > 12000) {
            throw new IllegalArgumentException(
                    "Speech output exceeds 12000 characters"
            );
        }

        Matcher matcher = PAUSE_PATTERN.matcher(speech);

        while (matcher.find()) {

            int milliseconds = Integer.parseInt(
                    matcher.group(1)
            );

            if (milliseconds < 150 || milliseconds > 450) {
                throw new IllegalArgumentException(
                        "Pause duration must be between 150ms and 450ms"
                );
            }
        }

        if (speech.contains("[pause:")
                && !PAUSE_PATTERN.matcher(speech)
                        .replaceAll("")
                        .equals(speech.replaceAll(
                                "\\[pause:[^\\]]*\\]",
                                ""
                        ))) {

            throw new IllegalArgumentException(
                    "Invalid pause marker format"
            );
        }

        if (speech.contains("[emphasis]")
                && !speech.contains("[/emphasis]")) {

            throw new IllegalArgumentException(
                    "Unclosed emphasis marker"
            );
        }

        return speech;
    }

    /**
     * Executes an Ollama operation with retries and backoff.
     */
    private <T> T executeWithRetry(
            String operation,
            String prompt,
            ResponseParser<T> parser
    ) {

        RuntimeException lastException = null;

        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {

            try {

                log.info(
                        "Executing {}. Attempt {}/{}",
                        operation,
                        attempt,
                        MAX_ATTEMPTS
                );

                String response = chatModel.chat(prompt);

                if (response == null || response.isBlank()) {
                    throw new IllegalArgumentException(
                            "Ollama returned an empty response"
                    );
                }

                return parser.parse(response);

            } catch (InterruptedException exception) {

                Thread.currentThread().interrupt();

                throw new IllegalStateException(
                        "Interrupted during " + operation,
                        exception
                );

            } catch (Exception exception) {

                lastException = new IllegalStateException(
                        "Operation failed: " + operation
                                + ", attempt: " + attempt,
                        exception
                );

                log.warn(
                        "Operation {} failed on attempt {}: {}",
                        operation,
                        attempt,
                        exception.getMessage(),
                        exception
                );

                if (attempt < MAX_ATTEMPTS) {
                    waitBeforeRetry(attempt);
                }
            }
        }

        throw new IllegalStateException(
                "Operation failed after " + MAX_ATTEMPTS
                        + " attempts: " + operation,
                lastException
        );
    }

    /**
     * Exponential backoff with bounded random jitter.
     */
    private void waitBeforeRetry(int attempt) {

        long baseMillis =
                INITIAL_BACKOFF.toMillis()
                        * (1L << (attempt - 1));

        long jitter = ThreadLocalRandom.current()
                .nextLong(100, 501);

        try {

            Thread.sleep(baseMillis + jitter);

        } catch (InterruptedException exception) {

            Thread.currentThread().interrupt();

            throw new IllegalStateException(
                    "Interrupted while waiting for LLM retry",
                    exception
            );
        }
    }

    /**
     * Removes optional Markdown fences from LLM JSON output.
     */
    private String extractJson(String response) {

        String json = requireText(
                response,
                "LLM response"
        );

        if (json.startsWith("```json")) {
            json = json.substring(7).trim();
        } else if (json.startsWith("```")) {
            json = json.substring(3).trim();
        }

        if (json.endsWith("```")) {
            json = json.substring(
                    0,
                    json.length() - 3
            ).trim();
        }

        return json;
    }

    /**
     * Validates exact JSON fields and JSON value types.
     */
    private void validateObjectFields(
            JsonNode node,
            Set<String> expectedFields,
            String objectName
    ) {

        if (node == null || !node.isObject()) {
            throw new IllegalArgumentException(
                    objectName + " must be a JSON object"
            );
        }

        Set<String> actualFields = new HashSet<>();

        node.fieldNames().forEachRemaining(actualFields::add);

        if (!actualFields.equals(expectedFields)) {

            Set<String> missing = new HashSet<>(expectedFields);
            missing.removeAll(actualFields);

            Set<String> unexpected = new HashSet<>(actualFields);
            unexpected.removeAll(expectedFields);

            throw new IllegalArgumentException(
                    objectName + " has invalid fields. Missing="
                            + missing + ", unexpected=" + unexpected
            );
        }

        for (String field : expectedFields) {

            JsonNode value = node.get(field);

            if (value == null || value.isNull()) {
                throw new IllegalArgumentException(
                        objectName + " contains null field: " + field
                );
            }
        }

        if ("VideoPlan".equals(objectName)) {

            requireStringNode(node, "title", objectName);
            requireStringNode(node, "description", objectName);
            requireStringNode(node, "format", objectName);
            requireStringNode(node, "speechScript", objectName);

            if (!node.get("tags").isArray()) {
                throw new IllegalArgumentException(
                        "VideoPlan tags must be an array"
                );
            }

            if (!node.get("scenes").isArray()) {
                throw new IllegalArgumentException(
                        "VideoPlan scenes must be an array"
                );
            }

            JsonNode tags = node.get("tags");

            for (JsonNode tag : tags) {
                if (!tag.isTextual()) {
                    throw new IllegalArgumentException(
                            "Every tag must be a string"
                    );
                }
            }

            JsonNode scenes = node.get("scenes");

            for (int i = 0; i < scenes.size(); i++) {
                validateObjectFields(
                        scenes.get(i),
                        SCENE_FIELDS,
                        "Scene " + (i + 1)
                );
            }
        }

        if (objectName.startsWith("Scene ")) {

            requireIntegerNode(node, "index", objectName);
            requireStringNode(node, "narration", objectName);
            requireNumberNode(node, "durationSec", objectName);
            requireStringNode(node, "motionType", objectName);
            requireStringNode(node, "visualPrompt", objectName);
            requireStringNode(node, "negativePrompt", objectName);
            requireStringNode(node, "cameraMove", objectName);
            requireStringNode(node, "characterAction", objectName);
            requireStringNode(node, "emotion", objectName);
        }
    }

    private void requireStringNode(
            JsonNode node,
            String field,
            String objectName
    ) {

        if (!node.get(field).isTextual()) {
            throw new IllegalArgumentException(
                    objectName + "." + field + " must be a string"
            );
        }
    }

    private void requireIntegerNode(
            JsonNode node,
            String field,
            String objectName
    ) {

        if (!node.get(field).isIntegralNumber()) {
            throw new IllegalArgumentException(
                    objectName + "." + field + " must be an integer"
            );
        }
    }

    private void requireNumberNode(
            JsonNode node,
            String field,
            String objectName
    ) {

        if (!node.get(field).isNumber()) {
            throw new IllegalArgumentException(
                    objectName + "." + field + " must be numeric"
            );
        }
    }

    /**
     * Normalizes whitespace for narration comparison.
     */
    private String normalizeText(String value) {

        return value == null
                ? ""
                : value.replaceAll("\\s+", " ").trim();
    }

    /**
     * Validates required string input.
     */
    private static String requireText(
            String value,
            String fieldName
    ) {

        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(
                    fieldName + " cannot be empty"
            );
        }

        return value.trim();
    }

    /**
     * Parser used by retry operations.
     */
    @FunctionalInterface
    private interface ResponseParser<T> {

        T parse(String response) throws Exception;
    }

    /**
     * Immutable video plan.
     */
    public record VideoPlan(
            String title,
            String description,
            List<String> tags,
            String format,
            String speechScript,
            List<Scene> scenes
    ) {

        public VideoPlan {

            tags = tags == null
                    ? List.of()
                    : List.copyOf(tags);

            scenes = scenes == null
                    ? List.of()
                    : List.copyOf(scenes);
        }
    }

    /**
     * Immutable scene instructions.
     */
    public record Scene(
            int index,
            String narration,
            double durationSec,
            String motionType,
            String visualPrompt,
            String negativePrompt,
            String cameraMove,
            String characterAction,
            String emotion
    ) {
    }
}
