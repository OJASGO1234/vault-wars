package com.vaultwars.messaging;

import com.vaultwars.fraud.FraudRulesEngine;
import com.vaultwars.fraud.KafkaTopicNames;
import com.vaultwars.guardian.AiGuardian;
import com.vaultwars.transfer.TransferEventPublisher;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/** Thin Kafka adapters (kafka mode only): all logic lives in the handlers they call. */
@Component
@ConditionalOnProperty(name = "app.messaging.mode", havingValue = "kafka", matchIfMissing = true)
@RequiredArgsConstructor
public class KafkaListeners {

    private final FraudRulesEngine rulesEngine;
    private final AiGuardian aiGuardian;

    @KafkaListener(topics = TransferEventPublisher.TOPIC, groupId = "fraud-guardian")
    public void onTransferEvent(String json) {
        rulesEngine.onTransferEvent(json);
    }

    @KafkaListener(topics = KafkaTopicNames.FRAUD_REVIEW, groupId = "ai-guardian")
    public void onReviewRequest(String json) {
        aiGuardian.onReviewRequest(json);
    }
}
