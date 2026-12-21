package com.vaultwars.fraud;

/** Topic names for the fraud pipeline, kept in one place so producer and consumer cannot drift apart. */
public final class KafkaTopicNames {

    /** Cases the rules engine wants a second (AI) opinion on. */
    public static final String FRAUD_REVIEW = "fraud-review";

    private KafkaTopicNames() {
    }
}
