package com.aamir.youtube_agent.config;

import com.google.api.client.auth.oauth2.Credential;
import com.google.api.client.extensions.java6.auth.oauth2.AuthorizationCodeInstalledApp;
import com.google.api.client.extensions.jetty.auth.oauth2.LocalServerReceiver;
import com.google.api.client.googleapis.auth.oauth2.GoogleClientSecrets;
import com.google.api.client.googleapis.javanet.GoogleNetHttpTransport;
import com.google.api.client.http.javanet.NetHttpTransport;
import com.google.api.client.json.gson.GsonFactory;
import com.google.api.client.googleapis.util.Utils;
import com.google.api.client.util.store.FileDataStoreFactory;
import com.google.api.services.youtube.YouTube;
import com.google.api.services.youtubeAnalytics.v2.YouTubeAnalytics;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.List;
import com.aamir.youtube_agent.analytics.YouTubeAnalyticsService;

@Configuration
public class GoogleYouTubeConfig 
{

    private static final String APPLICATION_NAME =
            "Autonomous Daily YouTube Agent";

    private static final GsonFactory JSON_FACTORY =
            GsonFactory.getDefaultInstance();

    private static final List<String> SCOPES = List.of(
            "https://www.googleapis.com/auth/youtube.readonly",
            "https://www.googleapis.com/auth/yt-analytics.readonly"
    );

    @Value("${youtube.oauth.client-secret-path:./credentials/client_secret.json}")
    private String clientSecretPath;

    @Value("${youtube.oauth.token-directory:./data/oauth}")
    private String tokenDirectory;

    @Bean
    @Lazy
    public Credential googleCredential()
            throws IOException, GeneralSecurityException {

        Path credentialsPath = Path.of(clientSecretPath)
                .toAbsolutePath()
                .normalize();

        Path tokensPath = Path.of(tokenDirectory)
                .toAbsolutePath()
                .normalize();

        if (!Files.isRegularFile(credentialsPath)) {
            throw new IOException(
                    "Google OAuth credentials not found: " + credentialsPath
            );
        }

        Files.createDirectories(tokensPath);

        NetHttpTransport httpTransport =
                GoogleNetHttpTransport.newTrustedTransport();

        GoogleClientSecrets clientSecrets;

        try (Reader reader = Files.newBufferedReader(credentialsPath)) {
            clientSecrets = GoogleClientSecrets.load(
                    JSON_FACTORY,
                    reader
            );
        }

        var flow = new com.google.api.client.googleapis.auth.oauth2
                .GoogleAuthorizationCodeFlow.Builder(
                        httpTransport,
                        JSON_FACTORY,
                        clientSecrets,
                        SCOPES
                )
                .setDataStoreFactory(
                        new FileDataStoreFactory(tokensPath.toFile())
                )
                .setAccessType("offline")
                .build();

        LocalServerReceiver receiver =
                new LocalServerReceiver.Builder()
                        .setPort(8888)
                        .build();

        return new AuthorizationCodeInstalledApp(flow, receiver)
                .authorize("youtube-agent-user");
    }

    @Bean
    @Lazy
    public YouTube youtube(Credential googleCredential)
            throws GeneralSecurityException, IOException {

        return new YouTube.Builder(
                GoogleNetHttpTransport.newTrustedTransport(),
                JSON_FACTORY,
                googleCredential
        )
                .setApplicationName(APPLICATION_NAME)
                .build();
    }

    @Bean
    @Lazy
    public YouTubeAnalytics youtubeAnalytics(Credential googleCredential)
            throws GeneralSecurityException, IOException {

        return new YouTubeAnalytics.Builder(
                GoogleNetHttpTransport.newTrustedTransport(),
                JSON_FACTORY,
                googleCredential
        )
                .setApplicationName(APPLICATION_NAME)
                .build();
    }
    
    @Bean
    @Lazy
    public YouTubeAnalyticsService youtubeAnalyticsService(
            YouTube youtube,
            YouTubeAnalytics youtubeAnalytics) {

        return new YouTubeAnalyticsService(
                youtube,
                youtubeAnalytics
        );
    }
}

