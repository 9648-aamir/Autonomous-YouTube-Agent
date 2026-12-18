package com.aamir.youtube_agent.trends;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.model.chat.ChatModel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class TopicClusterService {

    private static final Logger log = LoggerFactory.getLogger(TopicClusterService.class);

    private static final int BATCH_SIZE = 5;
    private static final double MIN_CONFIDENCE = 0.65;

    private final ChatModel chatModel;
    private final ObjectMapper objectMapper;
    private final Path inputPath;
    private final Path outputPath;

    public TopicClusterService(
            ChatModel chatModel,
            ObjectMapper objectMapper,
            @Value("${trend.scored.output.path:./data/trends/scored-trends.json}") String inputPath,
            @Value("${trend.cluster.output.path:./data/trends/topic-clusters.json}") String outputPath) {
        this.chatModel = chatModel;
        this.objectMapper = objectMapper;
        this.inputPath = Path.of(inputPath).toAbsolutePath().normalize();
        this.outputPath = Path.of(outputPath).toAbsolutePath().normalize();
    }

    public TopicClusterResult clusterAndSaveTopics() throws IOException {
        log.info("Starting hybrid fixed-category topic clustering.");

        if (!Files.isRegularFile(inputPath)) {
            throw new IOException("Scored trends file not found: " + inputPath);
        }

        List<ScoredTrend> scoredTrends = objectMapper.readValue(
                inputPath.toFile(),
                objectMapper.getTypeFactory().constructCollectionType(List.class, ScoredTrend.class));

        if (scoredTrends == null || scoredTrends.isEmpty()) {
            throw new IllegalStateException("No scored videos available for clustering.");
        }

        Map<String, TopicCategory> assignments = new LinkedHashMap<>();
        List<ScoredTrend> needsLlm = new ArrayList<>();
        int ruleClassified = 0;
        int offTopic = 0;
        int titleGuardRejected = 0;
        int ollamaClassified = 0;
        int ollamaUnclassifiedOrRejected = 0;
        int ollamaFailedVideos = 0;

        // First classify only titles with clear, unambiguous topic signals.
        for (ScoredTrend scored : scoredTrends) {
            if (!hasVideo(scored)) {
                continue;
            }
            String videoId = scored.video().videoId();
            if (isClearlyOffTopic(scored)) {
                offTopic++;
                log.info("Video {} left unclassified by off-topic guard.", videoId);
                continue;
            }
            if (isClearlyNonTopicTitle(scored.video().title())) {
                titleGuardRejected++;
                log.info("Video {} left unclassified because its title does not identify a supported topic.", videoId);
                continue;
            }

            TopicCategory category = classifyDeterministically(scored);
            if (category != null) {
                assignments.put(videoId, category);
                ruleClassified++;
                log.debug("Video {} classified by title rules as {}.", videoId, category.label);
            } else {
                needsLlm.add(scored);
            }
        }

        log.info("Initial classification counts: ruleClassified={}, needsOllama={}, titleGuardRejected={}, offTopic={}",
                ruleClassified, needsLlm.size(), titleGuardRejected, offTopic);

        int totalBatches = (int) Math.ceil((double) needsLlm.size() / BATCH_SIZE);
        for (int start = 0; start < needsLlm.size(); start += BATCH_SIZE) {
            List<ScoredTrend> batch = needsLlm.subList(start, Math.min(start + BATCH_SIZE, needsLlm.size()));
            log.info("Classifying Ollama batch {} of {}", (start / BATCH_SIZE) + 1, totalBatches);
            try {
                Map<String, TopicCategory> batchAssignments = classifyBatch(batch);
                batchAssignments.forEach(assignments::putIfAbsent);
                ollamaClassified += batchAssignments.size();
                ollamaUnclassifiedOrRejected += batch.size() - batchAssignments.size();
            } catch (Exception exception) {
                ollamaFailedVideos += batch.size();
                log.error("Ollama classification failed for batch starting at index {}. Videos remain unclassified.",
                        start, exception);
            }
        }

        TopicClusterResult result = buildResult(scoredTrends, assignments);
        saveResult(result);

        log.info("======================================");
        log.info("TOPIC CLUSTERING COMPLETED");
        log.info("Total videos: {}", result.totalVideos());
        log.info("Rule-classified videos: {}", ruleClassified);
        log.info("Ollama-classified videos: {}", ollamaClassified);
        log.info("Ollama unclassified/rejected videos: {}", ollamaUnclassifiedOrRejected);
        log.info("Ollama failed-batch videos: {}", ollamaFailedVideos);
        log.info("Title-guard rejected videos: {}", titleGuardRejected);
        log.info("Off-topic rejected videos: {}", offTopic);
        log.info("Total clusters: {}", result.totalClusters());
        log.info("Unclassified videos: {}", result.unclassifiedCount());
        log.info("======================================");
        log.info("Saved topic clusters to: {}", outputPath);
        return result;
    }

    /** Returns a category only when the title itself contains a reasonably clear signal. */
    private TopicCategory classifyDeterministically(ScoredTrend scored) {
        String title = normalize(safe(scored.video().title()));
        if (title.isBlank() || isPlaceholderTitle(title) || isHashtagOnlyTitle(title)) {
            return null;
        }
        // Hashtags are metadata, not reliable evidence for assigning a topic.
        title = title.replaceAll("#[\\p{L}\\p{N}_]+", " ").replaceAll("\\s+", " ").trim();
        if (title.isBlank()) {
            return null;
        }

        // Urdu-script signals: classify only when the title contains a clear topic phrase.
        if ((title.contains("قرآن") || title.contains("قران"))
                && containsAny(title, "ترجمہ", "تلاوت", "تجوید", "حفظ")) {
            return TopicCategory.QURAN_RECITATION_TRANSLATION;
        }
        if (containsAny(title, "قیامت", "قیامت کا", "آخرت", "روزِ قیامت", "روز قیامت")) {
            return TopicCategory.AKHIRAH_QIYAMAH;
        }
        if (containsAny(title, "حدیث", "احادیث", "سنتِ", "سنت نبوی")) {
            return TopicCategory.HADITH_SUNNAH;
        }
        if (containsAny(title, "استغفار", "اذکار", "ذکر و اذکار", "تسبیح", "درود شریف",
                "مسنون دعا", "صبح و شام کی دعا", "صبح کی دعا", "شام کی دعا")) {
            return TopicCategory.DUA_DHIKR;
        }
        if (title.contains("نماز") && containsAny(title, "سکون", "مت چھوڑو", "نہ چھوڑو", "چھوڑنا")) {
            return TopicCategory.ISLAMIC_LIFE_LESSONS;
        }
        if (containsAny(title, "پاکیزگی نصف ایمان", "صفائی نصف ایمان", "حسن اخلاق",
                "اچھے اخلاق", "اخلاق و کردار", "سچائی", "ایمانداری")) {
            return TopicCategory.AKHLAQ_CHARACTER;
        }
        // A named Surah title is a Quran signal; the specific Surah Ad-Duha case
        // appeared in the reviewed output and should not fall into Dua & Dhikr.
        if (containsAny(title, "سورۃ الضحی", "سورة الضحى", "سورہ الضحی", "سورۃ والضحی",
                "سورة والضحى", "سورہ والضحی", "سورت الضحی", "سورت والضحی", "صورت وضحی")) {
            return TopicCategory.QURAN_RECITATION_TRANSLATION;
        }

        // Explicit Quran explanation takes precedence over a general translation mention.
        if (containsAny(title, "tafseer", "tafsir", "quran explained", "surah explained",
                "quran explanation", "meaning of ayat", "quranic reflection", "quran lessons")) {
            return TopicCategory.QURAN_TAFSEER_LESSONS;
        }

        if (containsAny(title, "sahih hadith", "hadith about", "hadith in urdu", "40 hadith",
                "hadees", "hadees in urdu", "sunnah of", "prophet's saying", "prophet said")) {
            return TopicCategory.HADITH_SUNNAH;
        }

        if (containsAny(title, "qiyamat", "qiamat", "qiyamah", "qayamat", "akhirah", "akhirat", "day of judgment",
                "day of judgement", "afterlife", "jannah", "jahannam", "grave", "qabar", "death")) {
            return TopicCategory.AKHIRAH_QIYAMAH;
        }

        if (containsAny(title, "istighfar", "astaghfar", "zikr", "dhikr", "tasbeeh", "tasbih",
                "morning dua", "evening dua", "dua for", "dua e", "dua-e", "masnoon dua",
                "daily dua", "supplication", "wazifa", "dua before", "dua after",
                "beautiful duas", "beautiful dua")) {
            return TopicCategory.DUA_DHIKR;
        }

        // Surah/Ayat + translation or recitation is a Quran translation/recitation signal.
        if ((title.contains("कुरान") && containsAny(title, "urdu translation", "urdu tarjuma", "ترجمہ"))
                || containsAny(title, "quran urdu translation", "urdu quran translation",
                "quran ka urdu tarjuma", "quran kareem urdu")) {
            return TopicCategory.QURAN_RECITATION_TRANSLATION;
        }

        if (containsAny(title, "tajweed", "tajwid", "makhraj", "makharij",
                "tilawat", "qirat", "quran recitation", "quran tilawat")) {
            return TopicCategory.QURAN_RECITATION_TRANSLATION;
        }

        boolean surahOrAyat = containsAny(title, "surah", "ayat", "ayaat", "verse", "quran", "quraan");
        boolean translationOrRecitation = containsAny(title, "translation", "tarjuma", "urdu tarjuma",
                "tilawat", "recitation", "qirat", "tajweed", "tajwid", "makhraj");
        if ((surahOrAyat && translationOrRecitation)
                || containsAny(title, "quran recitation", "quran translation", "quran tilawat",
                "surah recitation", "surah translation", "quran kareem urdu")) {
            return TopicCategory.QURAN_RECITATION_TRANSLATION;
        }

        if (containsAny(title, "prophet story", "story of prophet", "stories of prophets", "sahaba story",
                "islamic history", "battle of", "history of islam", "incident from islamic history")) {
            return TopicCategory.ISLAMIC_STORIES_HISTORY;
        }

        if (containsAny(title, "akhlaq", "good manners", "islamic manners", "honesty", "humility",
                "respect your", "character building", "cleanliness is half", "pakizgi nisf iman",
                "pakizgi nisf e iman")) {
            return TopicCategory.AKHLAQ_CHARACTER;
        }

        if (containsAny(title, "islamic motivation", "islamic motivational", "motivational islamic",
                "islamic reminder", "islamic reminders", "iman strong", "strengthen your iman",
                "tawakkul", "trust allah", "hope in allah")) {
            return TopicCategory.ISLAMIC_MOTIVATION;
        }

        // This title is about balancing enjoining good and forbidding wrong in daily practice.
        if (containsAny(title, "amr aur nahi ka tawazun", "amar aur nahi ka tawazun")) {
            return TopicCategory.ISLAMIC_LIFE_LESSONS;
        }

        // Clear Urdu/Roman-Urdu titles from the latest review.
        // A Quran ayah being revealed/referenced is treated as a Quran lesson, not a generic story.
        if (containsAny(title, "قرآن کی آیت", "قران کی آیت", "quran ki ayat", "quranic ayah revealed")) {
            return TopicCategory.QURAN_TAFSEER_LESSONS;
        }

        // Explicit request to strengthen faith is motivational content.
        if (containsAny(title, "ایمان مضبوط", "ہمارا ایمان مضبوط کر دے", "iman mazboot",
                "imaan mazboot", "strengthen my iman", "strengthen our iman")) {
            return TopicCategory.ISLAMIC_MOTIVATION;
        }

        // Marriage and sustenance guidance are practical everyday-life lessons.
        if (containsAny(title, "لڑکی کی شادی", "نکاح کی اہمیت", "nikah ki ahmiyat",
                "ladki ki shadi", "ladkiyon ki shadi", "importance of nikah", "marriage in islam")) {
            return TopicCategory.ISLAMIC_LIFE_LESSONS;
        }
        if (containsAny(title, "رزق میں برکت", "رزق مین برکت", "rizq mein barkat",
                "barkat in rizq", "blessings in sustenance")) {
            return TopicCategory.ISLAMIC_LIFE_LESSONS;
        }
        if (containsAny(title, "بسم اللہ الرحمن الرحیم", "بسم الله الرحمن الرحيم",
                "begin with the name of allah", "start with the name of allah")) {
            return TopicCategory.ISLAMIC_LIFE_LESSONS;
        }

        // Accountability on the Day of Judgment is an Akhirah signal.
        if (containsAny(title, "accountability on judgment day", "hisab on qiyamat",
                "hisab on qayamat", "judgment day accountability")) {
            return TopicCategory.AKHIRAH_QIYAMAH;
        }

        // Generic Islamic life guidance needs a clear life/practice signal, not just an Islamic hashtag.
        if (containsAny(title, "life lesson", "islamic lesson", "gratitude to allah", "shukr",
                "sabr", "patience in islam", "family in islam", "early marriage", "never leave salah",
                "never leave namaz", "peace in prayer", "duniya ki haqeeqat", "allah ki mohabbat",
                "namaz mein sukoon", "namaz kabhi mat chhodo", "namaz kabhi na chhodo")) {
            return TopicCategory.ISLAMIC_LIFE_LESSONS;
        }

        return null;
    }

    private Map<String, TopicCategory> classifyBatch(List<ScoredTrend> batch) throws IOException {
        String response = chatModel.chat(buildPrompt(batch));
        if (response == null || response.isBlank()) {
            throw new IOException("Ollama returned an empty classification response.");
        }

        JsonNode root = objectMapper.readTree(extractJson(response));
        JsonNode assignmentsNode = root.isArray() ? root : root.path("assignments");
        if (!assignmentsNode.isArray()) {
            throw new IOException("Invalid Ollama response: assignments array missing.");
        }

        Set<String> validVideoIds = batch.stream().filter(this::hasVideo)
                .map(item -> item.video().videoId()).collect(Collectors.toSet());
        Map<String, TopicCategory> result = new LinkedHashMap<>();

        for (JsonNode node : assignmentsNode) {
            String videoId = node.path("videoId").asText("").trim();
            String categoryName = node.hasNonNull("category")
                    ? node.path("category").asText("").trim()
                    : node.path("topic").asText("").trim();
            double confidence = node.path("confidence").asDouble(0.0);

            if (videoId.isBlank() || !validVideoIds.contains(videoId)) {
                log.warn("Ignoring unknown or blank video ID returned by Ollama: {}", videoId);
                continue;
            }
            if (categoryName.equalsIgnoreCase("UNCLASSIFIED")) {
                log.debug("Video {} intentionally marked UNCLASSIFIED by Ollama.", videoId);
                continue;
            }
            if (confidence < MIN_CONFIDENCE || confidence > 1.0) {
                log.debug("Video {} left unclassified because confidence {} is below threshold.",
                        videoId, confidence);
                continue;
            }

            TopicCategory category = TopicCategory.fromLabel(categoryName);
            if (category == null) {
                log.warn("Video {} returned an unsupported category: {}", videoId, categoryName);
                continue;
            }

            ScoredTrend scored = batch.stream()
                    .filter(item -> hasVideo(item) && videoId.equals(item.video().videoId()))
                    .findFirst().orElse(null);
            if (scored == null || isClearlyOffTopic(scored)
                    || isClearlyNonTopicTitle(scored.video().title())) {
                log.info("Video {} rejected by title/relevance guard.", videoId);
                continue;
            }

            // A clear title-based rule always overrides the model, preventing SEO/description drift.
            TopicCategory titleCategory = classifyDeterministically(scored);
            if (titleCategory != null && titleCategory != category) {
                log.info("Title-rule override for video {}: Ollama={}, titleRule={}",
                        videoId, category.label, titleCategory.label);
                category = titleCategory;
            }

            result.putIfAbsent(videoId, category);
        }
        return result;
    }

    private String buildPrompt(List<ScoredTrend> batch) throws IOException {
        List<Map<String, String>> videos = new ArrayList<>();
        for (ScoredTrend scored : batch) {
            if (!hasVideo(scored)) continue;
            Map<String, String> video = new LinkedHashMap<>();
            video.put("videoId", safe(scored.video().videoId()));
            video.put("title", safe(scored.video().title()));
            videos.add(video);
        }

        String categories = """
                1. Quran Recitation & Translation: Quran recitation, tilawat, tajweed, Surah/Ayat recitation or Quran translation.
                2. Quran Tafseer & Lessons: explicit explanation, tafseer, meaning, context or lessons based on Quranic verses.
                3. Dua & Dhikr: dua, supplication, adhkar, zikr, istighfar, tasbeeh and remembrance.
                4. Hadith & Sunnah: explicit Hadith/Hadees, sayings of Prophet Muhammad, Hadith collections or Sunnah practices.
                5. Islamic Life Lessons: practical Islamic guidance for everyday life, family, gratitude, patience and faith.
                6. Islamic Stories & History: stories of Prophets, Sahaba, Islamic historical events and incidents.
                7. Akhlaq & Character: manners, honesty, humility, respect, cleanliness and personal conduct.
                8. Akhirah & Qiyamah: death, grave, afterlife, Qiyamah, Judgment Day, Jannah and Jahannam.
                9. Islamic Motivation: faith-based motivation, hope, tawakkul and strengthening faith when no more specific category fits.
                """;

        return """
                You are a careful YouTube topic classifier for an Islamic reminders channel.
                Assign each supplied video to exactly one allowed category or UNCLASSIFIED.

                ALLOWED CATEGORIES:
                %s

                RULES:
                - Return the exact category label, or UNCLASSIFIED.
                - Classify using the video title only. The title is the only supplied content evidence.
                - Ignore hashtags, generic SEO terms, channel names and promotional text.
                - Do not infer a topic from descriptions, tags, search queries or channel boilerplate.
                - If the title is vague, ambiguous, or only a generic bayan/reminder phrase, return UNCLASSIFIED.
                - Do not use views, likes, comments, search query or popularity.
                - A Surah/Ayat with translation, tarjuma, tilawat or recitation is Quran Recitation & Translation.
                - Explicit tafseer, tafsir or explanation of Quran is Quran Tafseer & Lessons.
                - Explicit Hadith/Hadees or Sunnah content is Hadith & Sunnah.
                - Dua, zikr, dhikr, tasbeeh and istighfar content is Dua & Dhikr.
                - Qiyamat, Akhirat, death, grave, Jannah or Jahannam content is Akhirah & Qiyamah.
                - Do not classify a title containing only hashtags or a placeholder such as [Video ka Topic].
                - A generic word such as bayan, Islamic, Quranic, reminder or dua alone is insufficient.
                - Do not treat a quote or slogan as Hadith unless the title explicitly identifies it as Hadith/Hadees
                  or clearly refers to the Prophet's saying or Sunnah.
                - A list of Muslim/Islamic baby or girls' names is outside the current taxonomy: UNCLASSIFIED.
                - A clear Surah name such as Surah Ad-Duha is Quran Recitation & Translation unless the title
                  explicitly says tafseer, tafsir or explanation.
                - Urdu and Roman Urdu spelling variants should be interpreted by their meaning, not exact spelling.
                - A title explicitly about strengthening iman is Islamic Motivation.
                - Marriage guidance (for example, Nikah Ki Ahmiyat) and blessings in rizq are Islamic Life Lessons.
                - A Quran ayah/revelation title without a recitation or translation cue is Quran Tafseer & Lessons.
                - Bismillah / beginning actions in Allah's name as practical guidance is Islamic Life Lessons, not Dua & Dhikr.
                - Explicit accountability for deeds on Judgment Day is Akhirah & Qiyamah; vague "hisab" alone is insufficient.
                - Unrelated travel, countries, architecture, gaming, sports or engineering must be UNCLASSIFIED.
                - Do not guess what is in the video. When evidence is insufficient, use UNCLASSIFIED.
                - Return one assignment for every supplied video ID. Confidence must be from 0.0 to 1.0.

                OUTPUT ONLY valid JSON, with no Markdown fences:
                {
                  "assignments": [
                    {"videoId": "original ID", "category": "Dua & Dhikr", "confidence": 0.90}
                  ]
                }

                VIDEOS:
                %s
                """.formatted(categories, objectMapper.writeValueAsString(videos));
    }

    private boolean isClearlyOffTopic(ScoredTrend scored) {
        String text = normalize(safe(scored.video().title()) + " " + safe(scored.video().description()));
        return containsAny(text, "ayutthaya", "fortnite", "gameplay", "video game", "football match",
                "cricket match", "travel vlog", "tourism", "architecture project", "civil engineering",
                "mechanical engineering");
    }

    /**
     * Titles such as baby-name lists do not identify one of the current nine
     * content clusters. Keep them unclassified instead of forcing Life Lessons.
     */
    private boolean isClearlyNonTopicTitle(String rawTitle) {
        String title = normalize(rawTitle);

        // Hashtags are metadata. A title made only of hashtags has no topic evidence.
        String withoutHashtags = title.replaceAll("#[\\p{L}\\p{N}_]+", " ")
                .replaceAll("[|,;.!؟?]+", " ").replaceAll("\\s+", " ").trim();
        if (withoutHashtags.isBlank()) {
            return true;
        }

        // These titles are too generic to support any of the nine fixed categories.
        if (containsAny(withoutHashtags,
                "dil ko hila dene wala bayan", "دل کے سکون کے لیے",
                "quran urdu reels", "islamic quotes in urdu", "urdu islamic quotes",
                // A speaker/channel name plus a generic bayan label does not identify a topic.
                "peer ajmal raza qadri new bayan",
                // A Quran quote is not, by itself, recitation, translation or tafseer.
                "wahi jilata aur marta hai", "urdu quran quote", "quran quote",
                // Generic quote/recognition titles do not establish a concrete Islamic topic.
                "logu ki pehchan", "logon ki pehchan", "motivational quotes in urdu",
                // Forgiveness wording alone is not evidence of a dua or dhikr video.
                "گناہوں کی معافی",
                // Broad Quran reflections do not prove that the video contains tafseer or explanation.
                "quranic reflections", "a journey through the quran",
                // This isolated statement does not identify one of the supported topic clusters.
                "جس نے کفر کیا تو اس کا ضرر اسی کو ہے")) {
            return true;
        }

        // A generic exported filename is not enough to identify recitation or translation.
        if (withoutHashtags.matches(".*\\bquran\\s+urdu\\s+reels?\\s*\\(.*")) {
            return true;
        }

        return containsAny(withoutHashtags, "islamic girl names", "muslim girl names", "muslim baby names",
                "islamic baby names", "baby girl names", "baby boy names",
                "لڑکیوں کے اسلامی نام", "اسلامی لڑکیوں کے نام", "بچیوں کے اسلامی نام");
    }

    private boolean isPlaceholderTitle(String title) {
        return title.contains("[video ka topic]") || title.equals("video title")
                || title.equals("untitled") || title.equals("no title");
    }

    private boolean isHashtagOnlyTitle(String title) {
        String withoutTags = title.replaceAll("#[\\p{L}\\p{N}_]+", " ").trim();
        return withoutTags.isBlank();
    }

    private String normalize(String value) {
        return safe(value).toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").trim();
    }

    private boolean containsAny(String text, String... terms) {
        for (String term : terms) {
            if (text.contains(term)) return true;
        }
        return false;
    }

    private TopicClusterResult buildResult(List<ScoredTrend> scoredTrends,
                                           Map<String, TopicCategory> assignments) {
        Map<TopicCategory, List<ScoredTrend>> grouped = new EnumMap<>(TopicCategory.class);
        List<ScoredTrend> unclassified = new ArrayList<>();

        for (ScoredTrend scored : scoredTrends) {
            if (!hasVideo(scored)) {
                unclassified.add(scored);
                continue;
            }
            TopicCategory category = assignments.get(scored.video().videoId());
            if (category == null) {
                unclassified.add(scored);
            } else {
                grouped.computeIfAbsent(category, ignored -> new ArrayList<>()).add(scored);
            }
        }

        List<TopicCluster> clusters = new ArrayList<>();
        for (TopicCategory category : TopicCategory.values()) {
            List<ScoredTrend> videos = grouped.get(category);
            if (videos != null && !videos.isEmpty()) clusters.add(createCluster(category.label, videos));
        }
        clusters.sort(Comparator.comparingDouble(TopicCluster::medianScore).reversed());

        return new TopicClusterResult(Instant.now().toString(), scoredTrends.size(), clusters.size(),
                unclassified.size(), clusters, unclassified);
    }

    private TopicCluster createCluster(String topic, List<ScoredTrend> videos) {
        List<Double> scores = videos.stream().map(ScoredTrend::totalScore).sorted().toList();
        double medianScore = median(scores);
        double averageFreshness = videos.stream().mapToDouble(ScoredTrend::freshnessScore).average().orElse(0.0);
        Set<String> uniqueChannels = videos.stream().filter(this::hasVideo)
                .map(video -> safe(video.video().channelTitle()).trim())
                .filter(channel -> !channel.isBlank())
                .map(channel -> channel.toLowerCase(Locale.ROOT))
                .collect(Collectors.toCollection(LinkedHashSet::new));
        List<ScoredTrend> sortedVideos = videos.stream()
                .sorted(Comparator.comparingDouble(ScoredTrend::totalScore).reversed()).toList();
        return new TopicCluster(topic, videos.size(), uniqueChannels.size(), round(medianScore),
                round(averageFreshness), sortedVideos);
    }

    private double median(List<Double> sortedValues) {
        if (sortedValues.isEmpty()) return 0.0;
        int middle = sortedValues.size() / 2;
        if (sortedValues.size() % 2 == 0) {
            return (sortedValues.get(middle - 1) + sortedValues.get(middle)) / 2.0;
        }
        return sortedValues.get(middle);
    }

    private String extractJson(String response) {
        String cleaned = response.trim();
        if (cleaned.startsWith("```")) {
            cleaned = cleaned.replaceFirst("^```(?:json)?\\s*", "");
            cleaned = cleaned.replaceFirst("\\s*```$", "");
        }
        int firstBrace = cleaned.indexOf('{');
        int firstArray = cleaned.indexOf('[');
        int start;
        if (firstBrace < 0) start = firstArray;
        else if (firstArray < 0) start = firstBrace;
        else start = Math.min(firstBrace, firstArray);
        if (start < 0) throw new IllegalArgumentException("No JSON found in Ollama response.");
        int end = Math.max(cleaned.lastIndexOf('}'), cleaned.lastIndexOf(']'));
        if (end < start) throw new IllegalArgumentException("Incomplete JSON in Ollama response.");
        return cleaned.substring(start, end + 1);
    }

    private void saveResult(TopicClusterResult result) throws IOException {
        Path parent = outputPath.getParent();
        if (parent != null) Files.createDirectories(parent);
        objectMapper.writerWithDefaultPrettyPrinter().writeValue(outputPath.toFile(), result);
    }

    private boolean hasVideo(ScoredTrend scored) {
        return scored != null && scored.video() != null
                && scored.video().videoId() != null && !scored.video().videoId().isBlank();
    }

    private String safe(String value) {
        return value == null ? "" : value;
    }

    private double round(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private enum TopicCategory {
        QURAN_RECITATION_TRANSLATION("Quran Recitation & Translation"),
        QURAN_TAFSEER_LESSONS("Quran Tafseer & Lessons"),
        DUA_DHIKR("Dua & Dhikr"),
        HADITH_SUNNAH("Hadith & Sunnah"),
        ISLAMIC_LIFE_LESSONS("Islamic Life Lessons"),
        ISLAMIC_STORIES_HISTORY("Islamic Stories & History"),
        AKHLAQ_CHARACTER("Akhlaq & Character"),
        AKHIRAH_QIYAMAH("Akhirah & Qiyamah"),
        ISLAMIC_MOTIVATION("Islamic Motivation");

        private final String label;

        TopicCategory(String label) {
            this.label = label;
        }

        private static TopicCategory fromLabel(String value) {
            if (value == null || value.isBlank()) return null;
            String normalized = value.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
            return switch (normalized) {
                case "quran recitation & translation", "quran translation",
                     "quran recitation and translation" -> QURAN_RECITATION_TRANSLATION;
                case "quran tafseer & lessons", "quran tafsir & lessons",
                     "quran tafseer and lessons" -> QURAN_TAFSEER_LESSONS;
                case "dua & dhikr", "dua and dhikr", "dua and zikr" -> DUA_DHIKR;
                case "hadith & sunnah", "hadith and sunnah" -> HADITH_SUNNAH;
                case "islamic life lessons" -> ISLAMIC_LIFE_LESSONS;
                case "islamic stories & history", "islamic stories and history" -> ISLAMIC_STORIES_HISTORY;
                case "akhlaq & character", "akhlaq and character" -> AKHLAQ_CHARACTER;
                case "akhirah & qiyamah", "qiyamah & akhirah", "akhirat and qiyamat",
                     "qiyamah and akhirah" -> AKHIRAH_QIYAMAH;
                case "islamic motivation" -> ISLAMIC_MOTIVATION;
                default -> null;
            };
        }
    }
}
