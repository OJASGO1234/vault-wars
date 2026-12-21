package com.vaultwars.ai;

import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.googleai.GoogleAiGeminiChatModel;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

/**
 * Creates the Gemini chat model only when an API key is configured. Without a key the bean
 * is absent and the AI Guardian switches itself off, so the app still starts for anyone
 * who has not set GEMINI_API_KEY. Low temperature = more consistent fraud verdicts.
 */
@Configuration
public class AiConfig {

    @Bean
    @ConditionalOnExpression("!'${app.ai.gemini-api-key:}'.isBlank()")
    public ChatModel geminiChatModel(@Value("${app.ai.gemini-api-key}") String apiKey,
                                     @Value("${app.ai.model}") String modelName) {
        return GoogleAiGeminiChatModel.builder()
                .apiKey(apiKey)
                .modelName(modelName)
                .temperature(0.2)
                // Gemini 3 attaches a "thought signature" to function-call turns and rejects the next
                // request (400 INVALID_ARGUMENT) if it is not sent back. During multi-step tool calling
                // we must therefore capture the thinking (returnThinking) and replay it (sendThinking).
                .returnThinking(true)
                .sendThinking(true)
                .timeout(Duration.ofSeconds(30))
                .build();
    }
}
