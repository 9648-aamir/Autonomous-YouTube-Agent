package com.aamir.youtube_agent.config;

import com.aamir.youtube_agent.brain.ContentBrainService;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.ollama.OllamaChatModel;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

@Configuration
public class OllamaConfig {

    @Bean
    public ChatModel chatModel() {
        return OllamaChatModel.builder()
                .baseUrl("http://localhost:11434")
                .modelName("llama3.2:3b")
                .temperature(0.35)
                .timeout(Duration.ofMinutes(10))
                .build();
    }

    @Bean
    public ContentBrainService contentBrainService(
            ChatModel chatModel,
            @Value("${content.character-sheet:A consistent fictional documentary presenter, with a natural appearance and consistent clothing.}")
            String characterSheetPrompt,
            @Value("${content.visual-style:cinematic photography, realistic lighting, detailed environments, professional composition, consistent visual identity}")
            String visualStyleSuffix,
            @Value("${content.fixed-seed:42}")
            long fixedSeed) {

        return new ContentBrainService(
                chatModel,
                characterSheetPrompt,
                visualStyleSuffix,
                fixedSeed
        );
    }
}