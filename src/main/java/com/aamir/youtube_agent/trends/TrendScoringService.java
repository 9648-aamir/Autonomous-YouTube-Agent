
package com.aamir.youtube_agent.trends;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

@Service
public class TrendScoringService {

    private static final Logger log =
            LoggerFactory.getLogger(TrendScoringService.class);

    private static final Set<String> ISLAMIC_KEYWORDS = Set.of(
            "islam", "islamic", "muslim", "quran", "qur'an", "koran",
            "hadith", "hadees", "dua", "duas", "namaz", "salah",
            "bayan", "seerah", "seerat", "sirah", "nabi", "prophet",
            "muhammad", "allah", "ramadan", "sabr", "shukr", "sukr",
            "tawakkul", "qayamat", "qiyamah", "akhirat", "akhirah",
            "jannah", "jahannam", "sunnah", "deen", "dawah",
            "islamic reminder", "islamic story", "quranic",
            "islami", "islamiyat", "madina", "madinah", "makkah",
            "sahaba", "sahabi", "sahabiyat", "islamic motivation",
            "islamic status", "tafsir", "tafseer", "tilawat",
            "quran recitation", "urdu translation", "quran translation"
    );

    private static final List<String> URDU_KEYWORDS = List.of(
            "اسلام", "اسلامی", "مسلمان", "قرآن", "قران", "حدیث",
            "دعا", "نماز", "قیامت", "نبی", "محمد", "اللہ", "صبر",
            "شکر", "آخرت", "جنت", "جہنم", "سیرت", "مدینہ", "مکہ",
            "بیان", "توبہ", "روزہ", "رمضان"
    );

    private static final Set<String> UNRELATED_KEYWORDS = Set.of(
            "nfl", "ncaaf", "american football", "touchdown",
            "quarterback", "soccer", "football edit", "football edits",
            "cricket", "gaming", "gameplay", "minecraft", "fortnite",
            "free fire", "pubg", "prank", "movie review"
    );

    private static final Set<String> PLACEHOLDER_PHRASES = Set.of(
            "[video ka topic]",
            "[video ka mukhtasar topic]",
            "[apna qari ka naam",
            "insert topic here",
            "your topic here",
            "add description here"
    );

    private static final double PRIOR_ENGAGEMENT_RATE = 0.03;
    private static final double PRIOR_VIEW_WEIGHT = 100.0;

    private final ObjectMapper objectMapper;
    private final Path inputPath;
    private final Path outputPath;

    public TrendScoringService(
            ObjectMapper objectMapper,
            @Value("${trend.output.path:./data/trends/latest-trends.json}")
            String inputPath,
            @Value("${trend.scored.output.path:./data/trends/scored-trends.json}")
            String outputPath) {

        this.objectMapper = objectMapper;
        this.inputPath = Path.of(inputPath).toAbsolutePath().normalize();
        this.outputPath = Path.of(outputPath).toAbsolutePath().normalize();
    }

    public List<ScoredTrend> scoreAndSaveTrends() throws IOException {

        log.info("Starting improved Islamic trend scoring");

        if (!Files.isRegularFile(inputPath)) {
            throw new IOException("Trend discovery file not found: " + inputPath);
        }

        TrendDiscoveryResult discovery = objectMapper.readValue(
                inputPath.toFile(),
                TrendDiscoveryResult.class
        );

        Instant now = Instant.now();

        List<TrendVideo> videos = discovery.videos() == null
                ? List.of()
                : discovery.videos();

        Set<String> seenFingerprints = new HashSet<>();
        List<ScoredTrend> scored = new ArrayList<>();

        for (TrendVideo video : videos) {

            if (video == null) {
                continue;
            }

            String fingerprint = createFingerprint(video);
            boolean duplicate = !fingerprint.isBlank()
                    && !seenFingerprints.add(fingerprint);

            scored.add(scoreVideo(video, now, duplicate));
        }

        scored.sort(
                Comparator.comparingDouble(ScoredTrend::totalScore).reversed()
        );

        saveResults(scored);

        log.info(
                "Trend scoring completed. Videos={}, output={}",
                scored.size(),
                outputPath
        );

        scored.stream()
                .limit(10)
                .forEach(trend -> log.info(
                        "Score={} | Relevance={} | Engagement={} | {}",
                        trend.totalScore(),
                        trend.relevanceCategory(),
                        trend.engagementScore(),
                        trend.video().title()
                ));

        return List.copyOf(scored);
    }

    private ScoredTrend scoreVideo(
            TrendVideo video,
            Instant now,
            boolean duplicate) {

        String title = normalizeText(video.title());
        String description = normalizeText(video.description());

        boolean unrelated = containsAny(
                title + " " + description,
                UNRELATED_KEYWORDS
        );

        int titleMatches = countMatches(title, ISLAMIC_KEYWORDS)
                + countMatches(title, URDU_KEYWORDS);

        int descriptionMatches = countMatches(
                description,
                ISLAMIC_KEYWORDS
        ) + countMatches(description, URDU_KEYWORDS);

        int totalMatches = titleMatches + descriptionMatches;

        double relevance = calculateRelevance(
                titleMatches,
                descriptionMatches,
                title,
                description,
                unrelated
        );

        double freshness = calculateFreshness(
                video.publishedAt(),
                now
        );

        double engagement = calculateEngagement(video);

        double velocityProxy = calculateViewVelocityProxy(video, now);

        double confidence = calculateDataConfidence(video.views());

        // The velocity component is a proxy, not measured growth.
        double rawTotal =
                relevance * 0.40
                + freshness * 0.10
                + engagement * 0.20
                + velocityProxy * 0.30;

        // Low-view videos have less reliable performance data.
        double total = rawTotal * confidence;

        if (duplicate) {
            total *= 0.65;
        }

        String category;

        if (unrelated) {
            category = "IRRELEVANT";
        } else if (relevance >= 75) {
            category = "HIGHLY_RELEVANT";
        } else if (relevance >= 45) {
            category = "MODERATELY_RELEVANT";
        } else {
            category = "LOW_RELEVANCE";
        }

        String reason = buildReason(
                totalMatches,
                titleMatches,
                descriptionMatches,
                unrelated,
                duplicate,
                confidence
        );

        return new ScoredTrend(
                video,
                round(total),
                round(relevance),
                round(freshness),
                round(engagement),
                round(velocityProxy),
                category,
                reason
        );
    }

    private double calculateRelevance(
            int titleMatches,
            int descriptionMatches,
            String title,
            String description,
            boolean unrelated) {

        if (unrelated) {
            return 0;
        }

        // Title evidence is more valuable than a long SEO description.
        double score = Math.min(70, titleMatches * 18.0)
                + Math.min(30, descriptionMatches * 4.0);

        String combined = title + " " + description;

        if (containsAny(combined, PLACEHOLDER_PHRASES)) {
            score -= 25;
        }

        score -= calculateKeywordStuffingPenalty(description);

        if (title.isBlank()) {
            score -= 10;
        }

        return clamp(score, 0, 100);
    }

    private double calculateKeywordStuffingPenalty(String description) {

        if (description.isBlank()) {
            return 0;
        }

        String[] words = description.split("\\s+");

        if (words.length < 30) {
            return 0;
        }

        int keywordCount = countMatches(
                description,
                ISLAMIC_KEYWORDS
        ) + countMatches(description, URDU_KEYWORDS);

        double keywordDensity = (double) keywordCount / words.length;

        double penalty = 0;

        if (keywordDensity > 0.20) {
            penalty += 10;
        }

        if (keywordDensity > 0.35) {
            penalty += 10;
        }

        if (words.length > 250 && keywordCount > 8) {
            penalty += 10;
        }

        return Math.min(penalty, 30);
    }

    private double calculateFreshness(
            String publishedAt,
            Instant now) {

        try {
            Instant published = Instant.parse(publishedAt);

            double ageHours = Math.max(
                    0,
                    Duration.between(published, now).toMinutes() / 60.0
            );

            if (ageHours <= 6) {
                return 100;
            }

            if (ageHours <= 24) {
                return 100 - ((ageHours - 6) / 18.0) * 15;
            }

            if (ageHours <= 72) {
                return 85 - ((ageHours - 24) / 48.0) * 35;
            }

            if (ageHours <= 168) {
                return 50 - ((ageHours - 72) / 96.0) * 30;
            }

            if (ageHours <= 336) {
                return 20 - ((ageHours - 168) / 168.0) * 20;
            }

            return 0;

        } catch (Exception exception) {
            return 0;
        }
    }

    private double calculateEngagement(TrendVideo video) {

        long views = Math.max(0, video.views());
        long likes = Math.max(0, video.likes());
        long comments = Math.max(0, video.comments());

        if (views == 0) {
            return 0;
        }

        long interactions = likes + comments;

        /*
         * Bayesian-style smoothing:
         * Adds a prior engagement rate so tiny samples do not
         * immediately receive a perfect score.
         */
        double estimatedRate =
                (interactions
                        + PRIOR_ENGAGEMENT_RATE * PRIOR_VIEW_WEIGHT)
                / (views + PRIOR_VIEW_WEIGHT);

        return clamp((estimatedRate / 0.10) * 100, 0, 100);
    }

    /*
     * This is lifetime views divided by video age.
     * It is NOT actual trend growth or measured momentum.
     */
    private double calculateViewVelocityProxy(
            TrendVideo video,
            Instant now) {

        try {
            if (video.views() <= 0) {
                return 0;
            }

            Instant published = Instant.parse(video.publishedAt());

            double ageHours = Math.max(
                    1,
                    Duration.between(published, now).toMinutes() / 60.0
            );

            double viewsPerHour = video.views() / ageHours;

            return clamp(
                    (Math.log1p(viewsPerHour) / Math.log1p(100_000)) * 100,
                    0,
                    100
            );

        } catch (Exception exception) {
            return 0;
        }
    }

    private double calculateDataConfidence(long views) {

        if (views <= 0) {
            return 0.35;
        }

        double sampleConfidence = Math.sqrt(
                (double) views / (views + 100.0)
        );

        return 0.35 + (0.65 * sampleConfidence);
    }

    private int countMatches(String text, Set<String> keywords) {

        if (text.isBlank()) {
            return 0;
        }

        int matches = 0;

        for (String keyword : keywords) {
            if (containsTerm(text, keyword)) {
                matches++;
            }
        }

        return matches;
    }

    private int countMatches(String text, List<String> keywords) {

        if (text.isBlank()) {
            return 0;
        }

        int matches = 0;

        for (String keyword : keywords) {
            if (containsTerm(text, keyword)) {
                matches++;
            }
        }

        return matches;
    }

    private boolean containsTerm(String text, String term) {

        if (term == null || term.isBlank()) {
            return false;
        }

        // Unicode-aware boundaries work for English and Urdu text.
        String regex = "(?iu)(?<![\\p{L}\\p{N}])"
                + Pattern.quote(term)
                + "(?![\\p{L}\\p{N}])";

        return Pattern.compile(regex).matcher(text).find();
    }

    private boolean containsAny(String text, Set<String> terms) {

        for (String term : terms) {
            if (containsTerm(text, term)) {
                return true;
            }
        }

        return false;
    }

    private String normalizeText(String value) {

        if (value == null) {
            return "";
        }

        return Normalizer.normalize(value, Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT)
                .replaceAll("\\s+", " ")
                .trim();
    }

    private String createFingerprint(TrendVideo video) {

        String title = normalizeText(video.title());

        if (title.isBlank()) {
            return "";
        }

        String channel = normalizeText(video.channelTitle());

        // Remove hashtags and punctuation to catch minor title variations.
        title = title.replaceAll("#[\\p{L}\\p{N}_]+", " ")
                .replaceAll("[^\\p{L}\\p{N}\\s]", " ")
                .replaceAll("\\s+", " ")
                .trim();

        return channel + "|" + title;
    }

    private String buildReason(
            int totalMatches,
            int titleMatches,
            int descriptionMatches,
            boolean unrelated,
            boolean duplicate,
            double confidence) {

        if (unrelated) {
            return "Matched an unrelated-content filter; Islamic relevance score set to zero.";
        }

        StringBuilder reason = new StringBuilder();

        reason.append("Islamic signals: ")
                .append(totalMatches)
                .append(" total, ")
                .append(titleMatches)
                .append(" in title and ")
                .append(descriptionMatches)
                .append(" in description. ");

        reason.append("View-data confidence: ")
                .append(Math.round(confidence * 100))
                .append("%. ");

        if (duplicate) {
            reason.append("Near-duplicate title from the same channel; ranking reduced. ");
        }

        reason.append("Engagement is smoothed for small view samples. ")
                .append("Velocity is estimated from lifetime views and age, not measured growth.");

        return reason.toString();
    }

    private double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }

    private double round(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private void saveResults(List<ScoredTrend> results) throws IOException {

        Path parent = outputPath.getParent();

        if (parent != null) {
            Files.createDirectories(parent);
        }

        objectMapper.writerWithDefaultPrettyPrinter()
                .writeValue(outputPath.toFile(), results);
    }
}
