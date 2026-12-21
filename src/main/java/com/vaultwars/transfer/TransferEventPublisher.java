package com.vaultwars.transfer;

import com.vaultwars.messaging.EventBus;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Bridges the DB transaction and the EventBus (Kafka or in-process). Events are only sent once the outcome of the
 * transaction is known: SUCCESS after commit (money really moved, so we never announce
 * a transfer that was rolled back) and BLOCKED after rollback (the rule exception
 * rolls the transaction back, yet fraud detection still needs to see the attempt).
 * Key = fromAccountId so all events of one account land in the same partition, in order.
 */
@Component
@RequiredArgsConstructor
public class TransferEventPublisher {

    public static final String TOPIC = "transactions";

    private final EventBus eventBus;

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
        eventBus.publishTransfer(event);
    }
}
