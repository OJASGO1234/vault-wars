package com.vaultwars.security;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@Configuration
@EnableWebSecurity
@RequiredArgsConstructor
public class SecurityConfig {

    private final JwtAuthFilter jwtAuthFilter;

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
            // CSRF protects browser cookie sessions; we use tokens, so it's not needed
            .csrf(csrf -> csrf.disable())
            // STATELESS: the server remembers nothing between requests; the token carries identity
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(auth -> auth
                .requestMatchers(org.springframework.http.HttpMethod.GET,
                        "/", "/index.html", "/app.js", "/styles.css", "/favicon.ico").permitAll() // dashboard (static)
                .requestMatchers("/auth/**", "/error", "/health").permitAll()
                .requestMatchers(org.springframework.http.HttpMethod.GET, "/public/**").permitAll() // read-only spectator API   // register + login + health probe: open to all
                .requestMatchers("/admin/**").hasRole("ADMIN")       // admin-only (Week 4: freezing)
                .anyRequest().authenticated())                       // everything else: token required
            // No/bad token -> 401
            .exceptionHandling(e -> e
                .authenticationEntryPoint((req, res, ex) -> {
                    res.setStatus(401);
                    res.setContentType("application/json");
                    res.getWriter().write("{\"status\":401,\"error\":\"Unauthorized\",\"message\":\"Login required: missing or invalid token\"}");
                })
                // Valid token but wrong role -> 403
                .accessDeniedHandler((req, res, ex) -> {
                    res.setStatus(403);
                    res.setContentType("application/json");
                    res.getWriter().write("{\"status\":403,\"error\":\"Forbidden\",\"message\":\"You don't have permission\"}");
                }))
            // Run our token guard before Spring's own login filter
            .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }

    /** BCrypt: one-way hash + random salt. "supersecret" -> "$2a$10$Xk9..." (can't be reversed) */
    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}