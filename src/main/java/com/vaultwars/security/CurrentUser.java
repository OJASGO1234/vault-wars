package com.vaultwars.security;

import com.vaultwars.customer.Role;

/** The logged-in user, extracted from the JWT on every request. */
public record CurrentUser(Long id, String email, Role role) {
    public boolean isAdmin() {
        return role == Role.ADMIN;
    }
}