package com.vaultwars.customer;

import com.vaultwars.common.NotFoundException;
import com.vaultwars.security.CurrentUser;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;

@RestController
@RequestMapping("/customers")
@RequiredArgsConstructor
public class CustomerController {
    

    private final CustomerRepository customerRepository;

    public record CustomerResponse(Long id, String name, String email, Role role, Instant createdAt) {
        static CustomerResponse from(Customer c) {
            return new CustomerResponse(c.getId(), c.getName(), c.getEmail(), c.getRole(), c.getCreatedAt());
        }
    }

    /** GET /customers/me -> my own profile */
    @GetMapping("/me")
    public CustomerResponse me(@AuthenticationPrincipal CurrentUser me) {
        return customerRepository.findById(me.id())
                .map(CustomerResponse::from)
                .orElseThrow(() -> new NotFoundException("Customer not found"));
    }
}