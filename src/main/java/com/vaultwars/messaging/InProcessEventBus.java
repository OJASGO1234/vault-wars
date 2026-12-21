package com.vaultwars.messaging;

import com.vaultwars.fraud.FraudRulesEngine;
import com.vaultwars.fraud.ReviewRequest;
import com.vaultwars.guardian.AiGuardian;
import com.vaultwars.transfer.TransferEvent;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * "Kafka-lite" for hosts without a broker. One single-thread executor per consumer, so each consumer sees its
 * events in order (like one partition). Queues are bounded and overflow is dropped with a warning: the caller
 * (an HTTP thread) is never blocked. Handlers are looked up lazily to avoid a bean cycle with the rules engine.
 * Events are lost on restart; that is the price of having no broker.
 */
@Component
@ConditionalOnProperty(name = "app.messaging.mode", havingValue = "inprocess")
@Slf4j
public class InProcessEventBus implements EventBus {

    private static final int QUEUE_CAPACITY = 1000;

    private final ObjectProvider<FraudRulesEngine> rulesEngine;
    private final ObjectProvider<AiGuardian> aiGuardian;
    private final ThreadPoolExecutor rulesExecutor = singleThread("fraud-rules");
    private final ThreadPoolExecutor guardianExecutor = singleThread("ai-guardian");

    public InProcessEventBus(ObjectProvider<FraudRulesEngine> rulesEngine, ObjectProvider<AiGuardian> aiGuardian) {
        this.rulesEngine = rulesEngine;
        this.aiGuardian = aiGuardian;
    }

    @Override
    public void publishTransfer(TransferEvent event) {
        submit(rulesExecutor, "transfer event", () -> rulesEngine.getObject().handle(event));
    }

    @Override
    public void publishReview(ReviewRequest request) {
        submit(guardianExecutor, "review request", () -> aiGuardian.getObject().handle(request));
    }

    private void submit(ThreadPoolExecutor executor, String what, Runnable task) {
        try {
            executor.execute(() -> {
                try {
                    task.run();
                } catch (Exception e) { // a failing handler must never kill the consumer thread
                    log.warn("In-process {} handler failed: {}", what, e.getMessage());
                }
            });
        } catch (RuntimeException e) { // queue full or shutting down
            log.warn("Dropped {}: {}", what, e.getMessage());
        }
    }

    private static ThreadPoolExecutor singleThread(String name) {
        return new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>(QUEUE_CAPACITY),
                r -> {
                    Thread t = new Thread(r, name);
                    t.setDaemon(true);
                    return t;
                });
    }

    @PreDestroy
    void shutdown() {
        rulesExecutor.shutdownNow();
        guardianExecutor.shutdownNow();
    }
}
