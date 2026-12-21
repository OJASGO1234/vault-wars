package com.vaultwars.transfer;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Bridges the DB transaction and Kafka. Events are only sent once the outcome of the
 * transaction is known: SUCCESS after commit (money really moved, so we never announce
 * a transfer that was rolled back) and BLOCKED after rollback (the rule exception
 * rolls the transaction back, yet fraud detection still needs to see the attempt).
 * Key = fromAccountId so all events of one account land in the same partition, in order.
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class TransferEventPublisher {

    public static final String TOPIC = "transactions";

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper objectMapper;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onCommit(TransferEvent event) {
        if (event.status() == TransferEvent.Status.SUCCESS) {
            send(event);
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_ROLLBACK)
    public void onRollback(TransferEvent event) {
        if (event.status() == TransferEvent.Status.BLOCKED) {
            send(event);
        }
    }

    private void send(TransferEvent event) {
        try {
            String json = objectMapper.writeValueAsString(event);
            kafkaTemplate.send(TOPIC, String.valueOf(event.fromAccountId()), json);
        } catch (JsonProcessingException e) {
            log.error("Could not serialize transfer event {}", event, e);
        }
    }
}
