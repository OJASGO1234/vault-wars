package com.vaultwars.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.vaultwars.fraud.KafkaTopicNames;
import com.vaultwars.fraud.ReviewRequest;
import com.vaultwars.transfer.TransferEvent;
import com.vaultwars.transfer.TransferEventPublisher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

/** Default bus: JSON on the "transactions" and "fraud-review" topics, keyed by the sender account id. */
@Component
@ConditionalOnProperty(name = "app.messaging.mode", havingValue = "kafka", matchIfMissing = true)
@RequiredArgsConstructor
@Slf4j
public class KafkaEventBus implements EventBus {

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper objectMapper;

    @Override
    public void publishTransfer(TransferEvent event) {
        try {
            kafkaTemplate.send(TransferEventPublisher.TOPIC, String.valueOf(event.fromAccountId()),
                    objectMapper.writeValueAsString(event));
        } catch (Exception e) {
            log.error("Could not publish transfer event {}", event, e);
        }
    }

    @Override
    public void publishReview(ReviewRequest request) {
        try {
            kafkaTemplate.send(KafkaTopicNames.FRAUD_REVIEW, String.valueOf(request.event().fromAccountId()),
                    objectMapper.writeValueAsString(request));
        } catch (Exception e) {
            log.warn("Could not send review request for account {}: {}", request.event().fromAccountId(), e.getMessage());
        }
    }
}
