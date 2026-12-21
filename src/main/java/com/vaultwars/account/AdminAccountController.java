package com.vaultwars.account;

import com.vaultwars.security.CurrentUser;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** Manual freeze/unfreeze for admins (ADMIN-only via SecurityConfig /admin/**). Recorded with the admin's email. */
@RestController
@RequestMapping("/admin/accounts")
@RequiredArgsConstructor
public class AdminAccountController {

    private final AccountAdminService adminService;

    @PostMapping("/{id}/freeze")
    public Map<String, Object> freeze(@PathVariable Long id,
                                      @RequestBody(required = false) Map<String, String> body,
                                      @AuthenticationPrincipal CurrentUser me) {
        String reason = body != null ? body.getOrDefault("reason", "manual freeze") : "manual freeze";
        adminService.freeze(id, reason, me.email());
        return Map.of("accountId", id, "status", "FROZEN");
    }

    @PostMapping("/{id}/unfreeze")
    public Map<String, Object> unfreeze(@PathVariable Long id, @AuthenticationPrincipal CurrentUser me) {
        adminService.unfreeze(id, me.email());
        return Map.of("accountId", id, "status", "ACTIVE");
    }
}
