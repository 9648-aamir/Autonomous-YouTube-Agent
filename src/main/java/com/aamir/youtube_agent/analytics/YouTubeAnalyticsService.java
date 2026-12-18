
package com.aamir.youtube_agent.analytics;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.api.client.googleapis.auth.oauth2.GoogleCredential;
import com.google.api.client.googleapis.javanet.GoogleNetHttpTransport;
import com.google.api.client.http.HttpTransport;
import com.google.api.client.json.gson.GsonFactory;
import com.google.api.services.youtube.YouTube;
import com.google.api.services.youtube.model.Channel;
import com.google.api.services.youtube.model.ChannelListResponse;
import com.google.api.services.youtubeAnalytics.v2.YouTubeAnalytics;
import com.google.api.services.youtubeAnalytics.v2.model.QueryResponse;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.google.api.services.youtube.model.PlaylistItem;
import com.google.api.services.youtube.model.PlaylistItemListResponse;
import com.google.api.services.youtube.model.Video;
import com.google.api.services.youtube.model.VideoListResponse;

import java.math.BigInteger;

/**
 * Retrieves channel information and YouTube Analytics reports.
 *
 * Uses a previously authorized OAuth refresh token.
 * Does not initiate interactive authentication.
 */
public final class YouTubeAnalyticsService {

    private static final Logger log =
            LoggerFactory.getLogger(YouTubeAnalyticsService.class);

    private static final String APPLICATION_NAME =
            "Autonomous Daily YouTube Agent";

    private static final String DATA_SCOPE =
            "https://www.googleapis.com/auth/youtube.readonly";

    private static final String ANALYTICS_SCOPE =
            "https://www.googleapis.com/auth/yt-analytics.readonly";

    private final YouTube youtube;
    private final YouTubeAnalytics analytics;

    /**
     * Creates the service using already configured Google API clients.
     */
    public YouTubeAnalyticsService(
            YouTube youtube,
            YouTubeAnalytics analytics
    ) {

        this.youtube = Objects.requireNonNull(youtube);
        this.analytics = Objects.requireNonNull(analytics);
    }

    /**
     * Builds the Google API clients using an existing OAuth refresh token.
     *
     * clientSecretPath:
     * Google OAuth client credentials JSON.
     *
     * tokenPath:
     * JSON file containing a previously authorized refresh_token.
     */
    public static YouTubeAnalyticsService create(
            Path clientSecretPath,
            Path tokenPath
    ) throws Exception {

        Objects.requireNonNull(clientSecretPath);
        Objects.requireNonNull(tokenPath);

        if (!Files.isRegularFile(clientSecretPath)) {
            throw new IOException(
                    "Google client credentials not found: "
                            + clientSecretPath
            );
        }

        if (!Files.isRegularFile(tokenPath)) {
            throw new IOException(
                    "OAuth token file not found: " + tokenPath
            );
        }

        ObjectMapper mapper = new ObjectMapper();

        JsonNode tokenJson = mapper.readTree(tokenPath.toFile());

        String refreshToken = tokenJson.path("refresh_token").asText();

        if (refreshToken.isBlank()) {
            throw new IOException(
                    "Refresh token is missing from: " + tokenPath
            );
        }

        GoogleCredential credential;

        try (Reader reader = Files.newBufferedReader(clientSecretPath)) {

            var clientSecrets =
                    com.google.api.client.googleapis.auth.oauth2
                            .GoogleClientSecrets.load(
                                    GsonFactory.getDefaultInstance(),
                                    reader
                            );

            credential = new GoogleCredential.Builder()
                    .setTransport(
                            GoogleNetHttpTransport.newTrustedTransport()
                    )
                    .setJsonFactory(GsonFactory.getDefaultInstance())
                    .setClientSecrets(clientSecrets)
                    .build();

            credential.setRefreshToken(refreshToken);
        }

        HttpTransport transport =
                GoogleNetHttpTransport.newTrustedTransport();

        YouTube youtube = new YouTube.Builder(
                transport,
                GsonFactory.getDefaultInstance(),
                credential
        )
                .setApplicationName(APPLICATION_NAME)
                .build();

        YouTubeAnalytics analytics = new YouTubeAnalytics.Builder(
                transport,
                GsonFactory.getDefaultInstance(),
                credential
        )
                .setApplicationName(APPLICATION_NAME)
                .build();

        log.info("YouTube API clients initialized successfully");

        return new YouTubeAnalyticsService(youtube, analytics);
    }

    /**
     * Retrieves channel metadata and daily analytics.
     *
     * The channel ID identifies the channel being analyzed.
     * Analytics reports are requested for the OAuth-authorized channel.
     */
    public ChannelAnalysis analyzeChannel(
            String channelId,
            LocalDate startDate,
            LocalDate endDate
    ) throws IOException {

        Objects.requireNonNull(channelId, "Channel ID is required");
        Objects.requireNonNull(startDate, "Start date is required");
        Objects.requireNonNull(endDate, "End date is required");

        if (channelId.isBlank()) {
            throw new IllegalArgumentException(
                    "Channel ID cannot be blank"
            );
        }

        if (startDate.isAfter(endDate)) {
            throw new IllegalArgumentException(
                    "Start date cannot be after end date"
            );
        }

        log.info(
                "Analyzing channel {} between {} and {}",
                channelId,
                startDate,
                endDate
        );

        Channel channel = fetchChannel(channelId);

        List<ChannelAnalysis.DailyMetric> metrics =
                fetchDailyMetrics(startDate, endDate);

        var snippet = channel.getSnippet();
        var statistics = channel.getStatistics();

        long subscribers = statistics.getSubscriberCount() == null
                ? 0L
                : statistics.getSubscriberCount().longValue();

        long views = statistics.getViewCount() == null
                ? 0L
                : statistics.getViewCount().longValue();

        long videos = statistics.getVideoCount() == null
                ? 0L
                : statistics.getVideoCount().longValue();

        ChannelAnalysis result = new ChannelAnalysis(
                channelId,
                snippet.getTitle(),
                snippet.getDescription(),
                subscribers,
                views,
                videos,
                metrics
        );

        log.info(
                "Channel analysis completed. Channel={}, subscribers={}, "
                        + "views={}, videos={}, dailyRecords={}",
                result.channelTitle(),
                result.subscriberCount(),
                result.totalViews(),
                result.totalVideos(),
                result.dailyMetrics().size()
        );

        return result;
    }

    /**
     * Retrieves public channel metadata and statistics.
     */
    private Channel fetchChannel(String channelId) throws IOException {

        ChannelListResponse response = youtube.channels()
                .list(List.of("snippet", "statistics"))
                .setId(List.of(channelId))
                .execute();

        if (response.getItems() == null
                || response.getItems().isEmpty()) {

            throw new IOException(
                    "YouTube channel not found: " + channelId
            );
        }

        return response.getItems().getFirst();
    }

    /**
     * Retrieves daily performance data for the authorized channel.
     */
    private List<ChannelAnalysis.DailyMetric> fetchDailyMetrics(
            LocalDate startDate,
            LocalDate endDate
    ) throws IOException {

    	QueryResponse response = analytics.reports()
    	        .query()
    	        .setIds("channel==MINE")
    	        .setStartDate(startDate.toString())
    	        .setEndDate(endDate.toString())
    	        .setMetrics(
    	                "views,estimatedMinutesWatched,"
    	                + "averageViewDuration,subscribersGained"
    	        )
    	        .setDimensions("day")
    	        .setSort("day")
    	        .execute();
    	
    	if (response.getRows() != null) {
    	    for (List<Object> row : response.getRows()) {
    	        System.out.println("Date: " + row.get(0));
    	        System.out.println("Views: " + row.get(1));
    	        System.out.println("Watch Minutes: " + row.get(2));
    	        System.out.println("Average View Duration: " + row.get(3));
    	        System.out.println("Subscribers Gained: " + row.get(4));
    	    }
    	}

        List<ChannelAnalysis.DailyMetric> result =
                new ArrayList<>();

        if (response.getRows() == null) {
            log.warn("No YouTube Analytics records returned");
            return result;
        }

        for (List<Object> row : response.getRows()) {

            if (row.size() < 5) {
                log.warn(
                        "Skipping malformed Analytics row: {}",
                        row
                );
                continue;
            }

            ChannelAnalysis.DailyMetric metric =
                    new ChannelAnalysis.DailyMetric(
                            String.valueOf(row.get(0)),
                            toLong(row.get(1)),
                            toDouble(row.get(2)),
                            toDouble(row.get(3)),
                            toLong(row.get(4))
                    );

            result.add(metric);
        }

        return List.copyOf(result);
    }

    private long toLong(Object value) {

        if (value instanceof Number number) {
            return number.longValue();
        }

        return Long.parseLong(String.valueOf(value));
    }

    private double toDouble(Object value) {

        if (value instanceof Number number) {
            return number.doubleValue();
        }

        return Double.parseDouble(String.valueOf(value));
    }
    

public ChannelVideos fetchAuthenticatedChannelVideos()
        throws IOException {

    log.info("Fetching authenticated YouTube channel");

    // 1. Identify the channel authorized through Google OAuth.
    ChannelListResponse channelResponse = youtube.channels()
            .list(List.of("snippet", "statistics", "contentDetails"))
            .setMine(true)
            .execute();

    if (channelResponse.getItems() == null
            || channelResponse.getItems().isEmpty()) {

        throw new IOException(
                "No YouTube channel found for the authorized Google account"
        );
    }

    Channel channel = channelResponse.getItems().getFirst();

    String channelId = channel.getId();
    String channelTitle = channel.getSnippet().getTitle();
    String channelDescription = channel.getSnippet().getDescription();

    // 2. Retrieve the uploads playlist ID.
    String uploadsPlaylistId = channel.getContentDetails()
            .getRelatedPlaylists()
            .getUploads();

    if (uploadsPlaylistId == null || uploadsPlaylistId.isBlank()) {
        throw new IOException(
                "Uploads playlist not found for channel: " + channelId
        );
    }

    log.info("Channel identified: {}", channelTitle);
    log.info("Channel ID: {}", channelId);
    log.info("Uploads playlist: {}", uploadsPlaylistId);

    // 3. Retrieve every video ID from the uploads playlist.
    List<String> videoIds = new ArrayList<>();

    String nextPageToken = null;

    do {
        var request = youtube.playlistItems()
                .list(List.of("contentDetails"))
                .setPlaylistId(uploadsPlaylistId)
                .setMaxResults(50L);

        if (nextPageToken != null) {
            request.setPageToken(nextPageToken);
        }

        PlaylistItemListResponse playlistResponse =
                request.execute();

        if (playlistResponse.getItems() != null) {
            for (PlaylistItem item : playlistResponse.getItems()) {

                if (item.getContentDetails() == null) {
                    continue;
                }

                String videoId =
                        item.getContentDetails().getVideoId();

                if (videoId != null && !videoId.isBlank()) {
                    videoIds.add(videoId);
                }
            }
        }

        nextPageToken = playlistResponse.getNextPageToken();

    } while (nextPageToken != null);

    log.info("Uploaded video IDs retrieved: {}", videoIds.size());

    // 4. Retrieve individual video information and statistics.
    List<UploadedVideo> uploadedVideos =
            fetchVideoDetails(videoIds);

    log.info(
            "Channel video retrieval completed. Channel={}, videos={}",
            channelTitle,
            uploadedVideos.size()
    );

    return new ChannelVideos(
            channelId,
            channelTitle,
            channelDescription,
            uploadsPlaylistId,
            List.copyOf(uploadedVideos)
    );
}


private List<UploadedVideo> fetchVideoDetails(
        List<String> videoIds) throws IOException {

    List<UploadedVideo> result = new ArrayList<>();

    for (int i = 0; i < videoIds.size(); i += 50) {

        int endIndex = Math.min(i + 50, videoIds.size());

        List<String> batch =
                videoIds.subList(i, endIndex);

        VideoListResponse response = youtube.videos()
                .list(List.of(
                        "snippet",
                        "contentDetails",
                        "statistics"
                ))
                .setId(batch)
                .execute();

        if (response.getItems() == null) {
            continue;
        }

        for (Video video : response.getItems()) {

            var snippet = video.getSnippet();
            var details = video.getContentDetails();
            var statistics = video.getStatistics();

            if (snippet == null) {
                continue;
            }

            String thumbnailUrl = null;

            if (snippet.getThumbnails() != null) {

                var thumbnails = snippet.getThumbnails();

                if (thumbnails.getHigh() != null) {
                    thumbnailUrl = thumbnails.getHigh().getUrl();

                } else if (thumbnails.getMedium() != null) {
                    thumbnailUrl = thumbnails.getMedium().getUrl();

                } else if (thumbnails.getDefault() != null) {
                    thumbnailUrl = thumbnails.getDefault().getUrl();
                }
            }

            UploadedVideo uploadedVideo = new UploadedVideo(
                    video.getId(),
                    snippet.getTitle(),
                    snippet.getDescription(),
                    snippet.getPublishedAt() == null
                            ? null
                            : snippet.getPublishedAt().toString(),
                    details == null ? null : details.getDuration(),
                    thumbnailUrl,
                    statistics == null
                            ? 0L
                            : toLong(statistics.getViewCount()),
                    statistics == null
                            ? 0L
                            : toLong(statistics.getLikeCount()),
                    statistics == null
                            ? 0L
                            : toLong(statistics.getCommentCount()),
                    snippet.getTags() == null
                            ? List.of()
                            : List.copyOf(snippet.getTags())
            );

            result.add(uploadedVideo);
        }
    }

    return result;
}

private long toLong(BigInteger value) {
    return value == null ? 0L : value.longValue();
}


public record ChannelVideos(
        String channelId,
        String channelTitle,
        String channelDescription,
        String uploadsPlaylistId,
        List<UploadedVideo> videos
) {
    public ChannelVideos {
        videos = videos == null
                ? List.of()
                : List.copyOf(videos);
    }
}

public record UploadedVideo(
        String videoId,
        String title,
        String description,
        String publishedAt,
        String duration,
        String thumbnailUrl,
        long views,
        long likes,
        long comments,
        List<String> tags
) {
    public UploadedVideo {
        tags = tags == null
                ? List.of()
                : List.copyOf(tags);
    }
}

}
