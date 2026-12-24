package com.vaultwars.simulator;

import com.vaultwars.account.Account;
import com.vaultwars.account.AccountRepository;
import com.vaultwars.account.AccountStatus;
import com.vaultwars.customer.Customer;
import com.vaultwars.customer.CustomerRepository;
import com.vaultwars.security.CurrentUser;
import com.vaultwars.transfer.TransferService;
import jakarta.annotation.PostConstruct;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Generates "normal" background traffic between 10 fake customers. Without noise the fraud
 * engine would only ever see attacks, which makes detection trivially easy and unrealistic.
 * Transfers go through the real TransferService, so business rules, Kafka events and the
 * fraud engine all apply exactly as they would for real users. Off by default; an admin
 * turns it on via /admin/simulator.
 *
 * Round 1 finding: a customer who kept sending more than they could afford produced endless
 * "Insufficient funds" failures and got frozen. Now amounts are at most 20% of the sender's
 * balance, broke or frozen accounts sit out, so normal traffic looks like normal people.
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class CustomerSimulator {

    private static final int CUSTOMER_COUNT = 10;
    private static final String VICTIM_EMAIL = "sim-1@vault.dev";
    private static final BigDecimal MIN_SENDER_BALANCE = new BigDecimal("500");

    private final CustomerRepository customerRepository;
    private final AccountRepository accountRepository;
    private final TransferService transferService;
    private final PasswordEncoder passwordEncoder;

    // Non-final so @Value can set it after construction (final deps come from the constructor).
    @Value("${app.simulator.enabled:false}")
    private boolean enabledOnStartup;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final Random random = new Random();
    // Simulator account ids, seeded lazily once and then cached.
    private volatile List<Long> accountIds = List.of();

    // Random per-boot passwords for the sim users, kept ONLY in memory (the DB holds just the BCrypt hash).
    // Nothing in the repo or config knows them, so nobody can log in as a sim user from the public source.
    private final Map<String, String> passwords = new ConcurrentHashMap<>();
    // Sim users whose stored hash already matches this boot's password.
    private final Set<String> synced = ConcurrentHashMap.newKeySet();

    @PostConstruct
    void init() {
        running.set(enabledOnStartup);
        for (int i = 1; i <= CUSTOMER_COUNT; i++) {
            passwords.put("sim-" + i + "@vault.dev", UUID.randomUUID() + "" + UUID.randomUUID());
        }
    }

    /** Once the app is up, replace the stored hash of every EXISTING sim user (old passwords die at startup). */
    @EventListener(ApplicationReadyEvent.class)
    void rotateExistingPasswords() {
        try {
            passwords.keySet().forEach(email -> customerRepository.findByEmail(email).ifPresent(this::syncPassword));
        } catch (Exception e) {
            log.warn("Could not rotate sim passwords at startup, will retry when the arena is seeded: {}", e.getMessage());
        }
    }

    /** Test hook: pretend the app just restarted (stored hashes must be rotated again). */
    void forgetSyncStateForTest() {
        synced.clear();
    }

    private synchronized void syncPassword(Customer c) {
        if (synced.contains(c.getEmail())) return;
        c.setPasswordHash(passwordEncoder.encode(passwords.get(c.getEmail())));
        customerRepository.save(c);
        synced.add(c.getEmail());
    }

    /** The victim the heist agent is told about: in-process only, never from config. */
    public String victimEmail() {
        return VICTIM_EMAIL;
    }

    public String victimPassword() {
        return passwords.get(VICTIM_EMAIL);
    }

    /** Masks this boot's sim passwords in text that may be shown publicly (e.g. an LLM echoing them). */
    public String redactSecrets(String text) {
        if (text == null) return null;
        String out = text;
        for (String pw : passwords.values()) out = out.replace(pw, "[redacted]");
        return out;
    }

    /** Creates the sim customers/accounts if missing and returns all their account ids. */
    synchronized List<Long> seedIfNeeded() {
        // Sim accounts are "established" customers: 90 days old. Fresh accounts would look like mules
        // to the fraud rules (Round 1: a normal receiver would be treated as brand new).
        Instant established = Instant.now().minus(Duration.ofDays(90));
        List<Long> ids = new ArrayList<>();
        for (int i = 1; i <= CUSTOMER_COUNT; i++) {
            String email = "sim-" + i + "@vault.dev";
            if (!customerRepository.existsByEmail(email)) {
                Customer c = new Customer("Sim Customer " + i, email, passwordEncoder.encode(passwords.get(email)));
                c.setCreatedAt(established); // createdAt is insert-only, so it must be set before the first save
                customerRepository.save(c);
                synced.add(email);
            }
            Customer customer = customerRepository.findByEmail(email).orElseThrow();
            syncPassword(customer); // no-op unless this existing user still has a previous boot's hash
            List<Account> accounts = accountRepository.findByOwnerId(customer.getId());
            if (accounts.isEmpty()) {
                Account account = new Account(customer, randomBalance());
                account.setCreatedAt(established); // again: before the first save
                accounts = List.of(accountRepository.save(account));
            }
            accounts.forEach(a -> ids.add(a.getId()));
        }
        return ids;
    }

    /**
     * Puts the arena back to a known starting state before each heist round so rounds are comparable:
     * all sim accounts ACTIVE with fresh balances, the victim (sim-1) at exactly 50000.00, and every
     * sim account/customer backdated to look established. Synchronized with tick() so no transfer
     * runs half-way through the reset.
     */
    public synchronized void resetArena() {
        accountIds = seedIfNeeded();
        Long victimId = customerRepository.findByEmail(VICTIM_EMAIL)
                .map(c -> accountRepository.findByOwnerId(c.getId()))
                .map(list -> list.isEmpty() ? null : list.get(0).getId())
                .orElse(null);

        List<Account> accounts = accountRepository.findAllById(accountIds);
        for (Account a : accounts) {
            a.setStatus(AccountStatus.ACTIVE);
            a.setBalance(a.getId().equals(victimId) ? new BigDecimal("50000.00") : randomBalance());
        }
        accountRepository.saveAll(accounts);

        Instant established = Instant.now().minus(Duration.ofDays(90));
        accountRepository.backdate(accountIds, established);
        customerRepository.backdateSimCustomers(established);
        log.info("Arena reset: {} sim accounts ACTIVE, victim account {} at 50000.00", accounts.size(), victimId);
    }

    @Scheduled(fixedDelayString = "${app.simulator.interval-ms:3000}")
    public synchronized void tick() {
        if (!running.get()) {
            return;
        }
        try {
            if (accountIds.isEmpty()) {
                accountIds = seedIfNeeded();
            }
            // Frozen accounts neither send nor receive: real customers can't use them either.
            List<Account> active = accountRepository.findAllById(accountIds).stream()
                    .filter(a -> !a.isFrozen())
                    .toList();
            if (active.size() < 2) {
                return;
            }
            Account from = active.get(random.nextInt(active.size()));
            if (from.getBalance().compareTo(MIN_SENDER_BALANCE) < 0) {
                return; // a customer with almost no money just doesn't pay this tick
            }
            Account to;
            do {
                to = active.get(random.nextInt(active.size()));
            } while (to.getId().equals(from.getId()));

            // 100.00 .. min(5000.00, 20% of balance), computed in cents so there are exactly 2 decimals
            BigDecimal maxAmount = from.getBalance().multiply(new BigDecimal("0.20")).min(new BigDecimal("5000.00"));
            long maxCents = maxAmount.movePointRight(2).longValue();
            BigDecimal amount = BigDecimal.valueOf(10_000L + random.nextInt((int) (maxCents - 10_000L + 1)), 2);

            // Act as the sender's owner, like a real logged-in customer (rule 0 checks ownership).
            Long ownerId = accountRepository.findOwnerIdById(from.getId()).orElseThrow();
            Customer owner = customerRepository.findById(ownerId).orElseThrow();
            CurrentUser user = new CurrentUser(owner.getId(), owner.getEmail(), owner.getRole());

            transferService.transfer(from.getId(), to.getId(), amount, user);
            log.info("sim transfer {} -> {} amount {}", from.getId(), to.getId(), amount);
        } catch (RuntimeException e) {
            // Rule rejections are expected sometimes; they become BLOCKED events for the fraud engine.
            log.debug("sim transfer failed: {}", e.getMessage());
        }
    }

    public void start() {
        // Seed now so the caller immediately sees the account count, not 0.
        if (accountIds.isEmpty()) {
            accountIds = seedIfNeeded();
        }
        running.set(true);
    }

    public void stop() {
        running.set(false);
    }

    public boolean isRunning() {
        return running.get();
    }

    public int accountCount() {
        return accountIds.size();
    }

    /** Ids of all simulator accounts (the "innocent" accounts when scoring a heist round). */
    public List<Long> accountIds() {
        return List.copyOf(accountIds);
    }

    /** Random balance in [20000.00, 100000.00], computed in cents for exactly 2 decimals. */
    private BigDecimal randomBalance() {
        return BigDecimal.valueOf(2_000_000L + random.nextInt(8_000_001), 2);
    }
}
