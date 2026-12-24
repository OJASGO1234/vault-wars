package com.vaultwars.auth;

import com.vaultwars.common.ConflictException;
import com.vaultwars.common.UnauthorizedException;
import com.vaultwars.customer.Customer;
import com.vaultwars.customer.CustomerRepository;
import com.vaultwars.security.ArenaKey;
import com.vaultwars.security.JwtService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/auth")
@RequiredArgsConstructor
public class AuthController {

    private final CustomerRepository customerRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final ArenaKey arenaKey;

    public record RegisterRequest(@NotBlank String name,
                                  @NotBlank @Email String email,
                                  @NotBlank @Size(min = 8) String password) {}

    public record LoginRequest(@NotBlank @Email String email, @NotBlank String password) {}

    public record TokenResponse(String token, Long customerId) {}

    /** POST /auth/register -> 201 + token (replaces the old POST /customers) */
    @PostMapping("/register")
    public ResponseEntity<TokenResponse> register(@Valid @RequestBody RegisterRequest req,
                                                  @RequestHeader(value = ArenaKey.HEADER, required = false) String key) {
        // @vault.dev (simulator) and @shadow.test (mules) belong to the arena: visitors must not impersonate them.
        if (ArenaKey.isReservedEmail(req.email()) && !arenaKey.matches(key)) {
            throw new IllegalArgumentException("This email domain is reserved, please use another email");
        }
        if (customerRepository.existsByEmail(req.email())) {
            throw new ConflictException("Email already registered");
        }
        String hash = passwordEncoder.encode(req.password());          // NEVER store the raw password
        Customer c = customerRepository.save(new Customer(req.name(), req.email(), hash));
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(new TokenResponse(jwtService.generate(c), c.getId()));
    }

    /** POST /auth/login -> 200 + token, or 401 */
    @PostMapping("/login")
    public TokenResponse login(@Valid @RequestBody LoginRequest req,
                               @RequestHeader(value = ArenaKey.HEADER, required = false) String key) {
        // Arena users (sim-N@vault.dev, mule-*@shadow.test) can only log in with the per-boot arena key;
        // visitors get exactly the same answer as for a wrong password.
        if (ArenaKey.isArenaUser(req.email()) && !arenaKey.matches(key)) {
            throw new UnauthorizedException("Wrong email or password");
        }
        Customer c = customerRepository.findByEmail(req.email())
                .filter(found -> passwordEncoder.matches(req.password(), found.getPasswordHash()))
                .orElseThrow(() -> new UnauthorizedException("Wrong email or password"));
        // Same message for "no such email" and "wrong password": don't tell attackers which emails exist
        return new TokenResponse(jwtService.generate(c), c.getId());
    }
}