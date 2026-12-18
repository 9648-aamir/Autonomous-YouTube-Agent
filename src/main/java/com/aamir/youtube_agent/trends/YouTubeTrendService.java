package com.aamir.youtube_agent.trends;

import com.aamir.youtube_agent.analytics.ChannelProfile;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.api.services.youtube.YouTube;
import com.google.api.services.youtube.model.SearchResult;
import com.google.api.services.youtube.model.Video;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

@Service
public class YouTubeTrendService {

    private static final Logger log = LoggerFactory.getLogger(YouTubeTrendService.class);

    private static final List<String> BASE_QUERIES = List.of(
            "Islamic reminders Urdu",
            "Islamic bayan Urdu",
            "Quranic reflections Urdu",
            "Seerah stories Urdu",
            "daily dua Urdu",
            "اسلامی بیان",
            "قرآنی واقعات",
            "روزانہ دعا"
    );

    private final YouTube youtube;
    private final ObjectMapper objectMapper;
    private final Path profilePath;
    private final Path outputPath;
    private final int searchDays;
    private final int maxQueries;
    private final long resultsPerQuery;
    private final String regionCode;
    private final String relevanceLanguage;

    public YouTubeTrendService(
            YouTube youtube,
            ObjectMapper objectMapper,
            @Value("${channel.profile.path:./data/channel-profile.json}") String profilePath,
            @Value("${trend.output.path:./data/trends/latest-trends.json}") String outputPath,
            @Value("${trend.search.days:14}") int searchDays,
            @Value("${trend.search.region:IN}") String regionCode,
            @Value("${trend.search.language:ur}") String relevanceLanguage,
            @Value("${trend.search.max-queries:5}") int maxQueries,
            @Value("${trend.search.max-results:25}") long resultsPerQuery) {

        this.youtube = Objects.requireNonNull(youtube);
        this.objectMapper = Objects.requireNonNull(objectMapper);
        this.profilePath = Path.of(profilePath).toAbsolutePath().normalize();
        this.outputPath = Path.of(outputPath).toAbsolutePath().normalize();
        this.searchDays = Math.max(1, searchDays);
        this.regionCode = regionCode == null || regionCode.isBlank() ? "IN" : regionCode;
        this.relevanceLanguage = relevanceLanguage == null || relevanceLanguage.isBlank()
                ? "ur" : relevanceLanguage;
        this.maxQueries = Math.max(1, Math.min(maxQueries, 10));
        this.resultsPerQuery = Math.max(1, Math.min(resultsPerQuery, 50));
    }

    public TrendDiscoveryResult discoverTrends() throws IOException {
        log.info("Starting Islamic YouTube trend discovery");

        ChannelProfile profile = loadChannelProfile();
        List<String> queries = buildSearchQueries(profile);

        log.info("Channel: {} | niche: {}", profile.channelTitle(), profile.primaryNiche());
        log.info("Search region: {} | relevance language: {}", regionCode, relevanceLanguage);
        log.info("Search queries: {}", queries);

        Instant publishedAfter = Instant.now().minus(searchDays, ChronoUnit.DAYS);
        Map<String, TrendVideo> discovered = new LinkedHashMap<>();

        for (String query : queries) {
            log.info("Searching YouTube for: {}", query);

            List<SearchResult> searchResults = searchVideos(query, publishedAfter);
            List<String> videoIds = searchResults.stream()
                    .filter(Objects::nonNull)
                    .map(SearchResult::getId)
                    .filter(Objects::nonNull)
                    .map(id -> id.getVideoId())
                    .filter(Objects::nonNull)
                    .distinct()
                    .toList();

            if (videoIds.isEmpty()) {
                continue;
            }

            for (Video video : fetchVideoDetails(videoIds)) {
                TrendVideo trend = mapTrendVideo(video, query);
                if (trend != null) {
                    discovered.putIfAbsent(trend.videoId(), trend);
                }
            }
        }

        List<TrendVideo> videos = new ArrayList<>(discovered.values());
        TrendDiscoveryResult result = new TrendDiscoveryResult(
                profile.primaryNiche(),
                regionCode,
                Instant.now().toString(),
                videos.size(),
                videos
        );

        saveResults(result);
        log.info("Trend discovery completed. Queries={}, videos={}, file={}",
                queries.size(), videos.size(), outputPath);

        return result;
    }

    private ChannelProfile loadChannelProfile() throws IOException {
        if (!Files.isRegularFile(profilePath)) {
            throw new IOException("Channel profile not found: " + profilePath);
        }

        ChannelProfile profile = objectMapper.readValue(profilePath.toFile(), ChannelProfile.class);
        if (profile.primaryNiche() == null || profile.primaryNiche().isBlank()) {
            throw new IOException("Channel profile has no primary niche.");
        }
        return profile;
    }

    private List<String> buildSearchQueries(ChannelProfile profile) {
        Map<String, String> queries = new LinkedHashMap<>();

        // Fixed queries keep discovery aligned with the channel's current Islamic direction.
        for (String query : BASE_QUERIES) {
            addQuery(queries, query);
        }

        // Add the channel's actual recurring topics with Urdu context.
        if (profile.recurringTopics() != null) {
            for (String topic : profile.recurringTopics()) {
                if (topic != null && !topic.isBlank()) {
                    addQuery(queries, topic.trim() + " Urdu Islamic bayan");
                }
            }
        }

        if (profile.secondaryNiches() != null) {
            for (String niche : profile.secondaryNiches()) {
                if (niche != null && !niche.isBlank()) {
                    addQuery(queries, niche.trim() + " Urdu");
                }
            }
        }

        return queries.values().stream().limit(maxQueries).toList();
    }

    private void addQuery(Map<String, String> queries, String query) {
        String key = query.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").trim();
        queries.putIfAbsent(key, query);
    }

    private List<SearchResult> searchVideos(String query, Instant publishedAfter) throws IOException {
        YouTube.Search.List request = youtube.search().list(List.of("id", "snippet"));
        request.setQ(query);
        request.setType(List.of("video"));
        request.setOrder("date");
        request.setPublishedAfter(publishedAfter.toString());
        request.setRegionCode(regionCode);
        request.setRelevanceLanguage(relevanceLanguage);
        request.setSafeSearch("moderate");
        request.setMaxResults(resultsPerQuery);

        var response = request.execute();
        return response.getItems() == null ? List.of() : response.getItems();
    }

    private List<Video> fetchVideoDetails(List<String> videoIds) throws IOException {
        if (videoIds == null || videoIds.isEmpty()) {
            return List.of();
        }

        YouTube.Videos.List request = youtube.videos().list(
                List.of("snippet", "statistics", "contentDetails"));
        request.setId(videoIds);

        var response = request.execute();
        return response.getItems() == null ? List.of() : response.getItems();
    }

    private TrendVideo mapTrendVideo(Video video, String searchQuery) {
        if (video == null || video.getSnippet() == null || video.getId() == null) {
            return null;
        }

        var snippet = video.getSnippet();
        var statistics = video.getStatistics();
        var details = video.getContentDetails();

        String thumbnailUrl = null;
        if (snippet.getThumbnails() != null) {
            if (snippet.getThumbnails().getHigh() != null) {
                thumbnailUrl = snippet.getThumbnails().getHigh().getUrl();
            } else if (snippet.getThumbnails().getDefault() != null) {
                thumbnailUrl = snippet.getThumbnails().getDefault().getUrl();
            }
        }

        long views = statistics != null && statistics.getViewCount() != null
                ? statistics.getViewCount().longValue() : 0L;
        long likes = statistics != null && statistics.getLikeCount() != null
                ? statistics.getLikeCount().longValue() : 0L;
        long comments = statistics != null && statistics.getCommentCount() != null
                ? statistics.getCommentCount().longValue() : 0L;

        return new TrendVideo(
                video.getId(),
                snippet.getTitle(),
                snippet.getDescription(),
                snippet.getChannelTitle(),
                snippet.getPublishedAt() == null ? null : snippet.getPublishedAt().toString(),
                thumbnailUrl,
                details == null ? null : details.getDuration(),
                views,
                likes,
                comments,
                searchQuery
        );
    }

    private void saveResults(TrendDiscoveryResult result) throws IOException {
        Path parent = outputPath.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        objectMapper.writerWithDefaultPrettyPrinter().writeValue(outputPath.toFile(), result);
    }
}
