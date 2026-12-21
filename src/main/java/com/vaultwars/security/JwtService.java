package com.vaultwars.security;

import com.vaultwars.customer.Customer;
import com.vaultwars.customer.Role;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;

/**
 * A JWT is a signed "ID card": {customerId, email, role, expiry} + a signature.
 * Anyone can READ it, but only the server (which knows the secret) can CREATE a valid one.
 * If a hacker edits it (e.g. changes role to ADMIN), the signature breaks and parse() rejects it.
 */
@Service
public class JwtService {

    private final SecretKey key;
    private final long expirationMinutes;

    // @Value reads from application.yml (which reads JWT_SECRET from launch.json)
    public JwtService(@Value("${app.jwt.secret}") String secret,
                      @Value("${app.jwt.expiration-minutes}") long expirationMinutes) {
        this.key = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
        this.expirationMinutes = expirationMinutes;
    }

    /** Called at login: build and sign a token for this customer. */
    public String generate(Customer c) {
        Instant now = Instant.now();
        return Jwts.builder()
                .subject(String.valueOf(c.getId()))          // who
                .claim("email", c.getEmail())
                .claim("role", c.getRole().name())           // what they're allowed to do
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plus(expirationMinutes, ChronoUnit.MINUTES))) // dies after 60 min
                .signWith(key)                               // the tamper-proof seal
                .compact();                                  // -> "eyJhbGciOi..."
    }

    /** Called on every request: verify the signature + expiry, then read who it is.
     *  Throws JwtException if fake, edited or expired. */
    public CurrentUser parse(String token) {
        Claims claims = Jwts.parser().verifyWith(key).build()
                .parseSignedClaims(token)
                .getPayload();
        return new CurrentUser(
                Long.valueOf(claims.getSubject()),
                claims.get("email", String.class),
                Role.valueOf(claims.get("role", String.class)));
    }
}