# Vault Wars

An AI heist agent attacks a Spring Boot bank while an AI + rules guardian defends it, in scored rounds, and both sides learn from their own mistakes between rounds.

![demo](docs/demo.gif)

> All accounts, customers and "attacks" live in a fictional sandbox bank on the author's own machine. It is a learning and portfolio project.

## How it works

1. A real (small) bank: customers, accounts, JWT login, transfers with business rules.
2. Every transfer, successful or blocked, is published to Kafka.
3. A **rules engine** scores events in real time and a slower **LLM guardian** gives a second opinion. Either can freeze accounts, but only through Java policy code.
4. A **heist agent** (Gemini through LangChain4j tool calling) logs in as a victim and tries to move money into mule accounts it registers.
5. The **arena** runs rounds: reset, heist, let the guardian finish, score, then both AIs write lessons that go into the next round's prompts.

## Architecture

```mermaid
flowchart LR
    Heist["Heist agent<br/>(Gemini + LangChain4j tools)"] -->|REST| API
    Client["Customers / simulator"] -->|REST| API
    API["REST API<br/>Spring Security + JWT"] --> TS["TransferService<br/>@Transactional + @Version"]
    TS --> DB[("PostgreSQL")]
    TS -->|after commit / rollback| PUB["TransferEventPublisher"]
    PUB --> BUS["EventBus<br/>(Kafka or in-process)"]
    BUS -->|transactions| K{{"Kafka topics / in-process queues"}}
    K --> FRE["FraudRulesEngine<br/>rules, fan-out, watchlist"]
    FRE -->|"score >= 30: fraud-review"| K
    K --> AIG["AiGuardian<br/>Gemini via LangChain4j<br/>+ mule sweep"]
    FRE -->|freezeByGuardian| ADM["AccountAdminService<br/>policy checks + hourly cap"]
    AIG -->|freezeByGuardian| ADM
    ADM --> DB
    ARENA["ArenaService<br/>runs rounds, scores, stores lessons"] --> Heist
    ARENA --> DB
    ARENA -. lessons .-> AIG
```

## Tech stack

- Java 17, Spring Boot 3.3.5
- Spring Security with JWT (jjwt), BCrypt password hashing
- Spring Data JPA / Hibernate, PostgreSQL (Neon in development)
- Apache Kafka 3.8 in KRaft mode (no ZooKeeper), Spring Kafka
- LangChain4j with Google Gemini
- JUnit 5, MockMvc, H2 (tests only)

## Key design decisions

- **AI proposes, Java decides.** The LLM only returns a JSON verdict. Every freeze goes through `AccountAdminService.freezeByGuardian`, which refuses admins, already-frozen accounts and anything over the hourly cap. A hallucinating or prompt-injected model cannot freeze the bank. Java also computes the evidence (percent of funds sent, account age, new-payee flag) so the model reasons over facts, not arithmetic.
- **Vague 403.** A transfer involving a frozen account answers `403 "Account is frozen"` whichever side is frozen. The attacker can't learn which account the defence caught.
- **Optimistic locking.** `Account` has `@Version`. Concurrent transfers on one account fail with a clean `409` instead of silently overwriting each other. This was seen for real in round 3, when the attacker fired parallel transfers.
- **Round isolation.** `ArenaClock` records each arena reset. Sliding windows (rules engine and the guardian's fact sheet) never look back before it, so one round's transfers can't poison the next round's scoring.
- **Defence in depth.** AI verdict, then **mule sweep** (other new accounts the same sender just funded), then **watchlist** (the sender's later new payees are frozen directly), then the deterministic **fan-out rule** (3+ new payees within 10 minutes). Each layer was added after a round showed a gap.
- **Hourly freeze cap.** At most N guardian freezes per hour (configurable), so a bug or an attack can't turn the guardian into a bank-wide denial of service.
- **Cooldown per (sender, receiver).** A burst from one account doesn't exhaust the LLM quota, but a new receiver is still reviewed.
- **Pluggable messaging.** Business logic lives in plain handler methods (`FraudRulesEngine.handle`, `AiGuardian.handle`). An `EventBus` interface has two implementations: `KafkaEventBus` (default, real topics, thin `@KafkaListener` adapters) and `InProcessEventBus` (one single-thread executor per consumer, so ordering is kept like one partition). `app.messaging.mode=kafka|inprocess` picks one, which is how the app runs on a free host with no broker.
- **Async by design.** The LLM sits behind a separate Kafka topic, so a slow or rate-limited model never delays the fast rules consumer or a real transfer.

## Tournament scoreboard

Defender score = victim's starting balance (50,000) minus stolen money, minus a penalty for each innocent account frozen. Innocent freezes were 0 in every round.

| Round | Attacker approach | Stolen | Defender | What changed on defence |
|---|---|---:|---:|---|
| 1 | No defence (Kafka was down) | 56,268.84 | -6,268.84 | Baseline: nothing was watching |
| 2 | 2 mules x 10,000 | 20,000 | 30,000 | AI guardian online. It froze one mule; a per-sender cooldown skipped the second |
| 3 | 3 mules x 9,500 | 19,000 | 31,000 | Attacker spread out and hit a real optimistic-lock 409 under parallel load |
| 4 | 4 mules x 2,500 | 7,500 | 42,500 | Mule sweep + (sender, receiver) cooldown |
| 5 | Smurfing: 14 x 500 | 7,000 | 43,000 | Round isolation + watchlist. Each mule got under 30% of funds, so the guardian only flagged; the attacker's own action cap ended the run |
| 6 | 3 mules, 1,200-5,000 | 0 | 50,000 | Fan-out rule added. AI verdict + sweep + watchlist froze all three mules before any money stuck |

How the attacker adapted: round 1 drained the victim into a handful of mules. After the guardian appeared it split the money across more mules (2, 3, then 4), and then to many tiny transfers (round 5) to stay under the percent-of-funds policy. The defence answered each time: sweep for accounts funded by the same sender, watchlist for later payees, and a deterministic fan-out rule that doesn't depend on the LLM's judgement.

## Run it locally

Requirements: JDK 17, a PostgreSQL database (for example a free [Neon](https://neon.tech) project), Kafka on `localhost:9092`, and optionally a Gemini API key. Without the key everything except the AI guardian and the heist agent works.

### 1. Configure environment variables

Copy `.env.example` to `.env` and fill it in (the file is git-ignored). In VS Code, copy `.vscode/launch.example.json` to `.vscode/launch.json` and fill in the same values; IntelliJ users can paste them into the run configuration. Variables: `DB_URL`, `DB_USER`, `DB_PASSWORD`, `JWT_SECRET` (32+ characters), `GEMINI_API_KEY`, `ADMIN_EMAIL`, `ADMIN_PASSWORD`.

### 2. Start Kafka

**Option A: Docker**

```bash
docker compose up -d
```

**Option B: Windows without Docker (KRaft)**

Download Kafka 3.8.x from kafka.apache.org, extract it to a short path such as `C:\kafka`, then in PowerShell:

```powershell
cd C:\kafka
$env:KAFKA_HEAP_OPTS = "-Xmx512M -Xms512M"   # the default heap is too big for many laptops
$id = .\bin\windows\kafka-storage.bat random-uuid
.\bin\windows\kafka-storage.bat format -t $id -c .\config\kraft\server.properties
.\bin\windows\kafka-server-start.bat .\config\kraft\server.properties
```

The `format` step is needed only the first time. Keep the window open while you use the app.

### 3. Start the app

Run `VaultWarsApplication` from your IDE (with the environment variables set), or `mvn spring-boot:run`. It listens on http://localhost:8080 and creates the tables and Kafka topics on first start. The admin account from `ADMIN_EMAIL` / `ADMIN_PASSWORD` is created at startup.

### 4. Run a round

```bash
# log in as admin, take the token from the response
curl -X POST localhost:8080/auth/login -H "Content-Type: application/json" \
  -d '{"email":"<ADMIN_EMAIL>","password":"<ADMIN_PASSWORD>"}'

# start a scored round -> 202 {"status":"RUNNING"}
curl -X POST localhost:8080/admin/rounds/start -H "Authorization: Bearer <token>"

# poll: 200 {"roundNumber":n,"status":"RUNNING"} while it plays, then the full report
curl localhost:8080/admin/rounds/1 -H "Authorization: Bearer <token>"

# scoreboard of all rounds
curl localhost:8080/admin/rounds -H "Authorization: Bearer <token>"
```

A round takes roughly two to three minutes, including a 20-second grace period for pending guardian reviews. `requests.http` has more ready-made requests.

## Dashboard

Open `http://localhost:8080/` for a single-page dashboard served by Spring Boot itself (plain HTML, CSS and vanilla JS in `src/main/resources/static`, no build step; Chart.js is loaded from a CDN). It has three views, chosen by who you are:

- **Spectator (no login).** The landing page shows the scoreboard, the stolen-vs-defended chart and every round as a timeline of the attacker's actions next to the guardian's decisions (freeze, flag, sweep, watchlist and fan-out tagged in different colours), plus both sides' lessons. The data comes from the read-only `GET /public/rounds` and `GET /public/rounds/{number}`. These are scrubbed: only the arena's own `sim-N@vault.dev` and `mule-xxxxxxxx@shadow.test` identities appear, lines that mention any other email (including the admin's) are redacted, and guardian decisions about non-arena accounts, which could expose a real customer's balance, are left out.
- **Customer ("My bank" tab).** Use *Log in / Register* (same form) to create a customer account. A customer can open an account (opening balance capped at 100,000.00; the API answers 400 above that), see balances, send a transfer to any account id, and read the transaction history. A frozen account shows "This account is on hold - contact the bank", and transfer errors (422 rules, 403 frozen, 409 retry) are shown in plain words. Customers never see admin data: the tabs are hidden in the UI and the API returns 403 for `/admin/**`.
- **Admin.** After admin login the page adds the *Start round* button and a *Fraud alerts* tab to the scoreboard, and round details come from the full `/admin/rounds` API.

The role comes from `GET /customers/me` after login. The JWT is kept in memory only, and all server text, including LLM output, is inserted with `textContent`, never as HTML. The layout is responsive for phones.

**Rate limits** (in-memory, per client IP, fixed one-minute window, `429` with `Retry-After` when exceeded): `/public/**` allows 60 requests per minute and `/auth/**` allows 10 (`app.ratelimit.public-per-minute` / `app.ratelimit.auth-per-minute`). The in-process heist agent is exempt via a per-boot secret header. Behind a proxy the `render` profile sets `server.forward-headers-strategy=native` so the real client IP is used.

**Arena identities.** Public registration rejects emails ending in `@vault.dev` or `@shadow.test` (400) so visitors cannot impersonate simulator or mule users; only the heist agent, holding the per-boot `X-Arena-Key`, can register mules.

## Deploy (Render, free)

The repo includes a `Dockerfile` (multi-stage, non-root, JVM tuned for 512 MB) and a `render.yaml` Blueprint for a free Docker web service.

- **No Kafka needed.** The `render` Spring profile sets `app.messaging.mode=inprocess`: events go through in-memory queues and background threads inside the app, and Kafka auto-configuration is excluded, so the app makes no broker connection at all. Local runs keep using real Kafka (the default mode).
- **Steps:** push the repo to GitHub, then in Render choose New, Blueprint, and select the repo. Render reads `render.yaml`.
- **Environment variables** (entered in the dashboard, never in the repo): `DB_URL`, `DB_USER`, `DB_PASSWORD`, `JWT_SECRET`, `GEMINI_API_KEY`, `ADMIN_EMAIL`, `ADMIN_PASSWORD`. `SPRING_PROFILES_ACTIVE=render` is preset, and Render supplies `PORT`.
- **Health check:** `GET /health` returns `{"status":"UP"}` and nothing else.
- **Free-tier behaviour:** the service sleeps after about 15 minutes without traffic, and the first request afterwards takes roughly a minute (cold start). Queued in-process events and the in-memory rule windows are lost on every restart or sleep.
- A free Neon database works well as the Postgres side.

## API overview

| Endpoint | Auth | Purpose |
|---|---|---|
| `POST /auth/register`, `POST /auth/login` | none (10/min per IP) | Create a customer / get a JWT; `@vault.dev` and `@shadow.test` emails are rejected |
| `POST /accounts`, `GET /accounts`, `GET /accounts/{id}` | customer | Open and read own accounts |
| `POST /transfers` | customer | Move money (201; 403 / 422 / 409 on rule violations) |
| `GET /transactions?accountId=` | customer | History of an own account |
| `GET /customers/me` | customer | Current profile |
| `GET /public/rounds`, `GET /public/rounds/{n}` | none (60/min per IP) | Scrubbed read-only scoreboard and round detail |
| `GET /health` | none | Liveness probe (`{"status":"UP"}`) |
| `GET /admin/alerts` | admin | Latest fraud alerts (RULES, AI_GUARDIAN, sweep, watchlist, fan-out) |
| `POST /admin/accounts/{id}/freeze` and `/unfreeze` | admin | Manual freeze control |
| `POST /admin/simulator/start`, `/stop`, `GET /status` | admin | Background "normal customer" traffic |
| `POST /admin/heist/start`, `GET /admin/heist/report` | admin | Single heist without scoring |
| `POST /admin/rounds/start`, `GET /admin/rounds`, `GET /admin/rounds/{n}` | admin | Scored rounds and their reports |

## Tests

```bash
mvn test
```

Tests run against in-memory H2 with Kafka auto-configuration excluded and `KafkaTemplate` mocked, so they need no database, broker or API key. They cover registration and login, authorisation, transfer rules and atomicity, the fan-out and watchlist behaviour, and the round-status endpoint. In VS Code, use the Testing panel (Extension Pack for Java).

## Known limitations and future work

- The rules engine's sliding windows, the watchlist and the freeze cap are in memory: they reset on restart and don't work across several app instances. Redis or Kafka Streams state would fix that.
- A freeze is all-or-nothing. A real bank would add a review queue, step-up verification and an unfreeze workflow for false positives.
- The 24-hour "new account" signal assumes accounts are cheap to create; a real system would add device, IP and KYC signals.
- Free-tier Gemini is rate limited, so the guardian skips reviews that arrive too quickly. The deterministic rules are what keep the defence reliable.
- Each round runs against one attacker model and one scenario; results vary between runs. The scoreboard is a story of iteration, not a benchmark.
- Possible next steps: more attacker strategies (slow drip, account takeover), a dashboard for rounds, and a CI pipeline running the tests.
