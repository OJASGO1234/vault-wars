package com.vaultwars.fraud;

import com.vaultwars.transfer.TransferEvent;

import java.util.List;

/** Message on the "fraud-review" topic: the triggering event plus what the rules already concluded. */
public record ReviewRequest(TransferEvent event, int ruleScore, List<String> ruleReasons) {
}
