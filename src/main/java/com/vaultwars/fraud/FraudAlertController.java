package com.vaultwars.fraud;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Read-only view of recent alerts. Access is limited to ADMIN by SecurityConfig (/admin/**). */
@RestController
@RequestMapping("/admin/alerts")
@RequiredArgsConstructor
public class FraudAlertController {

    private final FraudAlertRepository repository;

    @GetMapping
    public List<FraudAlert> latest() {
        return repository.findTop50ByOrderByCreatedAtDesc();
    }
}
