package com.vaultwars.messaging;

import com.vaultwars.fraud.ReviewRequest;
import com.vaultwars.transfer.TransferEvent;

/**
 * Where bank events go after a transfer. Two implementations: Kafka (default, local runs) and an in-process
 * bus with background threads (small hosts without a broker, e.g. Render's free tier).
 * Implementations must never block or fail the caller: a lost fraud event must not break a real transfer.
 */
public interface EventBus {

    /** Publish a transfer outcome. Ordering key = event.fromAccountId(). */
    void publishTransfer(TransferEvent event);

    /** Ask the AI guardian for a second opinion. Ordering key = request.event().fromAccountId(). */
    void publishReview(ReviewRequest request);
}
