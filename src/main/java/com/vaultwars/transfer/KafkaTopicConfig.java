package com.vaultwars.transfer;

import com.vaultwars.fraud.KafkaTopicNames;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

/**
 * Declares the topic in code so Spring creates it at startup if missing.
 * 3 partitions allow parallel consumers later; 1 replica because dev has a single broker.
 */
@Configuration
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(
        name = "app.messaging.mode", havingValue = "kafka", matchIfMissing = true)
public class KafkaTopicConfig {

    @Bean
    public NewTopic transactionsTopic() {
        return TopicBuilder.name(TransferEventPublisher.TOPIC)
                .partitions(3)
                .replicas(1)
                .build();
    }

    // Separate topic for AI review requests: slow, rate-limited LLM calls must not block
    // the fast rules consumer. One partition keeps reviews strictly sequential.
    @Bean
    public NewTopic fraudReviewTopic() {
        return TopicBuilder.name(KafkaTopicNames.FRAUD_REVIEW)
                .partitions(1)
                .replicas(1)
                .build();
    }
}
