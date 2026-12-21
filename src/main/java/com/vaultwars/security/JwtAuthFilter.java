package com.vaultwars.security;

import io.jsonwebtoken.JwtException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;

/**
 * The security guard at the door. For EVERY request:
 *  1. Look for the header  "Authorization: Bearer <token>"
 *  2. If the token is valid, tell Spring "this request is from user X"
 *  3. If missing or invalid, do nothing; SecurityConfig will answer 401
 */
@Component
@RequiredArgsConstructor
public class JwtAuthFilter extends OncePerRequestFilter {

    private final JwtService jwtService;

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String header = request.getHeader("Authorization");

        if (header != null && header.startsWith("Bearer ")) {
            String token = header.substring(7);              // cut off "Bearer "
            try {
                CurrentUser user = jwtService.parse(token);
                var auth = new UsernamePasswordAuthenticationToken(
                        user,                                // the "principal": who is calling
                        null,                                // no password needed: token already proved it
                        List.of(new SimpleGrantedAuthority("ROLE_" + user.role().name())));
                SecurityContextHolder.getContext().setAuthentication(auth); // "logged in" for this request
            } catch (JwtException | IllegalArgumentException e) {
                // fake / edited / expired token -> stay anonymous -> 401 later
            }
        }
        chain.doFilter(request, response);                   // pass the request on
    }
}