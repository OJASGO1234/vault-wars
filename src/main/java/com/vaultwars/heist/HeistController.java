package com.vaultwars.heist;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** Admin controls for the heist round (ADMIN-only via SecurityConfig /admin/**). */
@RestController
@RequestMapping("/admin/heist")
@RequiredArgsConstructor
public class HeistController {

    private final HeistService heistService;

    @PostMapping("/start")
    public ResponseEntity<Map<String, String>> start() {
        try {
            if (!heistService.start()) {
                return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("status", "ALREADY_RUNNING"));
            }
        } catch (IllegalStateException e) {
            // No Gemini key configured: the attacker AI cannot run.
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("error", e.getMessage()));
        }
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of("status", "RUNNING"));
    }

    @GetMapping("/report")
    public ResponseEntity<HeistReport> report() {
        HeistReport report = heistService.latestReport();
        return report == null ? ResponseEntity.notFound().build() : ResponseEntity.ok(report);
    }
}
