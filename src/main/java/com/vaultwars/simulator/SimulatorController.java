package com.vaultwars.simulator;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** Admin switch for the background-traffic simulator (ADMIN-only via SecurityConfig /admin/**). */
@RestController
@RequestMapping("/admin/simulator")
@RequiredArgsConstructor
public class SimulatorController {

    private final CustomerSimulator simulator;

    @PostMapping("/start")
    public Map<String, Object> start() {
        simulator.start();
        return status();
    }

    @PostMapping("/stop")
    public Map<String, Object> stop() {
        simulator.stop();
        return Map.of("running", false);
    }

    @GetMapping("/status")
    public Map<String, Object> status() {
        return Map.of("running", simulator.isRunning(), "accounts", simulator.accountCount());
    }
}
