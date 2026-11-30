# Muse Atlas · POPPY 1.0 Demo

A Java 21 / Spring Boot 4.2 reference application that simulates the three interaction families of
**POPPY 1.0 (Personal Agent Protocol)**, with **Muse Atlas** as the primary personal agent:

| # | Flow | Muse Atlas talks to | Protocol surface |
|---|------|---------------------|------------------|
| 1 | **Agent → MCP** | `atlas-knowledge-mcp` | MCP JSON-RPC 2.0: initialize, tools, resources, prompts, sampling |
| 2 | **Agent → Website** | `lisbon-museums.example` | POPPY web-agent policy, DOM/JSON-LD extraction, agent forms |
| 3 | **Agent → Agent** | `orion-concierge` | POPPY A2A: discovery, handshake, sealed envelopes, task delegation |

All three run on one **OAuth 2.0 / OIDC delegation profile**: authorization code + PKCE for the user,
RFC 8693 token exchange for audience-bound, down-scoped per-target tokens carrying an `act` (actor)
claim, and client credentials for service-to-agent callbacks.

Each hop is logged with five MDC attributes: `traceId`, `sessionId`, `sourceAgent`, `targetSystem`,
`poppyProtocolPhase`. Logs go to a human-readable console and to a structured JSON file.

> **About the POPPY 1.0 specification.** The specification text was not available when this was
> built. The wire shapes here (phases, headers, the agent card, the access policy, the envelope, the
> handshake) were designed from the requirements brief. Each design choice is listed in
> [POPPY 1.0 alignment](#poppy-10-alignment) with the class that implements it, so you can check them
> against the official spec and adjust.

---

## Contents

1. [Run the demo locally](#1-run-the-demo-locally)
2. [Understand the demo, step by step](#2-understand-the-demo-step-by-step)
   - [What to look for: Agent → MCP](#24-what-to-look-for-agent--mcp)
   - [What to look for: Web Browsing Engine](#25-what-to-look-for-web-browsing-engine)
   - [What to look for: Agent → Agent](#26-what-to-look-for-agent--agent-a2a)
3. [Developer guide: from log line to code](#3-developer-guide-from-log-line-to-code)
4. [Reference](#4-reference): [project layout](#project-layout), [POPPY 1.0 alignment](#poppy-10-alignment),
   [configuration](#configuration), [simulation boundaries](#simulation-boundaries), [extending](#extending)

---

## 1. Run the demo locally

### 1.1 Prerequisites

- **JDK 21 or newer.** Check with `java -version`. On macOS: `brew install openjdk@21`.
- **Maven is not needed.** The bundled wrapper (`./mvnw`) downloads it on first use.
- Optional: **`jq`** for the log and API recipes below (`brew install jq`).

### 1.2 Point your terminal at JDK 21

Maven runs on whichever JDK `JAVA_HOME` points to. Run this in every new terminal, or put it in your
shell profile:

```bash
cd path/to/poppy
export JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home   # Homebrew on Apple silicon
# or, if the JDK is registered with macOS:  export JAVA_HOME=$(/usr/libexec/java_home -v 21)
```

### 1.3 Start the demo

```bash
./mvnw spring-boot:run
```

The first run downloads Maven and the dependencies, which takes a minute or two. After that:

1. The server starts in about 2 seconds on port **8080**.
2. The three scenarios run on their own, in order, in about 2 more seconds.
3. A **report** prints at the end, finishing with `RESULT: ALL SCENARIOS PASSED ✔`.
4. **The server keeps running** so you can inspect it. Open a second terminal (repeat step 1.2 there)
   for the steps in section 2.

### 1.4 Open the visual simulator

With the server running, open **http://localhost:8080/** in a browser. There is one tab per simulation:

| Tab | Link | Runs | Lanes shown |
|-----|------|------|-------------|
| **Full journey** | `/#all` | login, then MCP → website → A2A in one session | all six systems |
| **MCP tools** | `/#mcp` | login, then the MCP flow only | Muse Atlas, IdP, MCP server |
| **Web browsing** | `/#web` | login, then the website flow only | Muse Atlas, IdP, website |
| **Agent → Agent** | `/#a2a` | login, then the A2A flow only | Muse Atlas, IdP, Orion, Orion's backend |

- **Run** sends your goal to the tab's endpoint and replays the recorded trace step by step. Each tab
  keeps its own last run, so you can switch between them and compare.
- **Logical steps.** A run logs about 220 events, so the timeline groups them into numbered steps under
  each stage. The full journey has 20 steps in 5 stages:

  | Stage | Steps |
  |-------|-------|
  | 1 Sign in & plan | 1.1 Sign in · 1.2 Plan the trip |
  | 2 Agent → MCP | 2.1 Get an MCP token · 2.2 Open the session · 2.3 Discover · 2.4 Call tools · 2.5 Sampling · 2.6 Close |
  | 3 Agent → Website | 3.1 Get a site token · 3.2 Read the rules · 3.3 Browse & extract · 3.4 Choose a museum · 3.5 Book a ticket |
  | 4 Agent → Agent | 4.1 Discover Orion · 4.2 Get an A2A token · 4.3 Handshake · 4.4 Delegate · 4.5 Track & collect · 4.6 Close |
  | 5 Wrap up | 5.1 Session closed |

  A single-flow tab shows stage 1, its own flow as stage 2, and *Wrap up* as stage 3. Each step header shows
  its status, how many events and HTTP calls it has, how long it took, and how many requests were rejected.
  - **Expand or collapse** a step by clicking its header. By default only the step being played is open,
    so earlier steps fold away as playback moves on. Untick *Open only the playing step* to keep them open,
    or use *Expand all* and *Collapse all*.
  - **Focus on one step** with its pin, or by clicking its card above the player. The full journey has one
    card per stage; the single-flow tabs have one card per step. Focus hides everything else and shows the
    step complete. Play then replays just that step, and *Previous* / *Next* move the focus along. Press
    Esc or *Show all steps* to leave. A focus is kept in the URL, for example `/#all/MCP.sampling` or
    `/#web/WEB`, so a link opens straight on that step.
  - **Step by step:** ⏪ / ⏩ in the player, or Shift+← / Shift+→, jump a whole step at a time. Tick *Pause
    after each step* to have playback stop at the end of every step.

  Each step is defined by the phases that start it (`STAGES` in `ui/app.js`). Events of other phases, such as
  token checks, state changes and capability negotiation, join the step they happen in. Steps only move
  forward, and something one system logs while handling another's call stays with that call, so every step
  is one unbroken stretch of the run.
- **The timeline** has one row per logged event and one lane per system. A solid arrow is a request, a
  dashed arrow is its response, and a dot is something a system did internally.
- **Click a row** (an event inside a step) to see what it means, which step it belongs to, its raw log line, the **HTTP call** behind it and its
  structured fields. The HTTP call has three tabs:
  - **Request:** URL, every header, and the body. JSON is pretty-printed and forms are shown as fields.
  - **Response:** status, every header, and the body.
  - **Cookies:** anything sent or set. POPPY uses bearer tokens, so this is normally empty and says so.

  Any JWT in a header or body can be expanded to show its decoded header and claims. A line saying how the
  step relates to the call tells you which case you're looking at:
  - it sends the request
  - it reads the response
  - another system logged it while handling the call
  - it made no call, in which case the most recent call before it is shown
- **The side panels** show the session state machine, the tokens issued so far, and context memory with
  where each fact came from.
- **Controls:** play and pause, step one event at a time, or jump a whole step. The keyboard works too:
  Space, ← → for events, Shift+← → for steps, Esc to leave a focus, and ← → on the tabs. The filters show
  only the categories that apply to the current tab. A step whose events are all filtered out is hidden.

A flow run on its own misses facts the earlier flows would have found, and falls back. The website books
the default 10:00 slot without MCP preferences. A2A books dinner on the planned date in Baixa without a
museum ticket. The museum site and restaurants only cover Lisbon, so vary the month or the number of days.

The page is plain HTML, CSS and JavaScript in `src/main/resources/static/`, with no build step and no
external downloads.

| Endpoint | Runs |
|----------|------|
| `POST /api/demo/run` | all three flows in one session |
| `POST /api/demo/run/{flow}` | one flow only: `mcp`, `web` or `a2a` (400 for anything else) |

Both take an optional body, `{"goal": "…"}`, up to 300 characters.

**How the HTTP calls are captured.** All outbound traffic goes through one `RestClient`.
`PoppyClientInterceptor` gives each call an id: it's sent as the `Poppy-Exchange-Id` header and also set
as the `exchangeId` MDC value on both sides. It keeps a copy of the full exchange in
`HttpExchangeRecorder`, which holds the last 3,000 exchanges in memory with bodies capped at 32 KB.
Every trace event records the `exchangeId` in flight, and `GET /api/traces/{traceId}/exchanges` returns
that trace's calls.

**What the copies hide.** These copies are served by the unauthenticated `/api`, so the recorder hides
anything that could be reused. That means JWT signatures, the secret half of HTTP Basic credentials and
`client_secret` form fields. JWT headers and claims stay readable, and the real traffic is unchanged.
One-time values such as the authorization code, PKCE verifier and booking form token are shown as-is,
because they are already used up when the call completes.

### 1.5 Other ways to run

```bash
# Run once and exit (exit code 0 = all scenarios passed). Useful in CI.
./mvnw spring-boot:run -Dspring-boot.run.arguments="--poppy.demo.exit-after-run=true"

# Use another port
./mvnw spring-boot:run -Dspring-boot.run.arguments="--server.port=9090"

# Print JSON on the console too (the JSON file is always written)
./mvnw spring-boot:run -Dspring-boot.run.profiles=json-console

# Executable jar
./mvnw package && java -jar target/poppy-demo-1.0.0.jar

# Start without auto-run, then trigger runs on demand
java -jar target/poppy-demo-1.0.0.jar --poppy.demo.auto-run=false
curl -s -X POST localhost:8080/api/demo/run | jq

# Tests: end-to-end trace assertions, security enforcement, crypto vectors, web policy
./mvnw test
```

### 1.6 Stop

Press `Ctrl+C` in the terminal running the server.

### 1.7 Troubleshooting

| Symptom | Cause and fix |
|---------|---------------|
| `Muse Atlas POPPY demo needs JDK 21+, but Maven is running on the JDK at …` | `JAVA_HOME` points to an older JDK. Redo step 1.2. |
| `UnsupportedClassVersionError … class file version 65.0 … up to 61.0` | Same cause: classes were built for Java 21 but launched on Java 17. Redo step 1.2. |
| `Port 8080 was already in use` | Add `--server.port=9090` (see 1.5) and use that port in the commands below. |
| `/usr/libexec/java_home -v 21` finds nothing | Homebrew JDKs aren't registered with macOS. Use the full path from step 1.2, or register it: `sudo ln -sfn /opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk /Library/Java/JavaVirtualMachines/openjdk-21.jdk` |

---

## 2. Understand the demo, step by step

### 2.1 The story

You give Muse Atlas one goal: *"Plan a 3-day cultural trip to Lisbon in March and book dinner after
a museum visit."* To do it, Muse Atlas logs the user in, makes a plan, and then works with three
other systems in turn. Each step uses what earlier steps learned:

```
   user goal
       │
       ▼
 ┌─────────────┐  1. log in + get delegation  ┌───────────┐
 │ Muse Atlas  │ ───────────────────────────► │ poppy-idp │  identity provider (OAuth 2.0 / OIDC)
 │ (the agent) │ ◄── per-target tokens ────── └───────────┘
 │             │
 │             │  2. MCP: weather, events, preferences, itinerary
 │             │ ───────────────────────────► atlas-knowledge-mcp   (MCP server)
 │             │
 │             │  3. Web: read museum site, pick the best museum, book a ticket
 │             │ ───────────────────────────► lisbon-museums.example (website)
 │             │
 │             │  4. A2A: ask another agent to book dinner near that museum
 │             │ ───────────────────────────► orion-concierge        (peer agent)
 └─────────────┘
```

All five systems run in one process, but they only talk over real HTTP with signed tokens, exactly
as they would if deployed separately. Muse Atlas, the MCP server, the website and the peer agent are
all part of this project. None of them are real external services.

### 2.2 Read a console line

```
20:01:59.242 INFO [e0badbb1|sess-642a1daf] muse-atlas → orion-concierge  A2A_TASK_RESULT  [A2A-TASK-RESULT] Task … COMPLETED
                   └trace──┘└─session───┘ └─who is calling whom────────┘ └─phase────────┘ └─tag + what happened
```

| Column | Meaning |
|--------|---------|
| **trace** | First 8 characters of the `traceId`. It changes per scenario, so it marks where each flow starts and ends. |
| **session** | The Muse Atlas session. It stays the same for the whole run and ties the three flows together. |
| **who → whom** | `sourceAgent → targetSystem`: the network hop this line belongs to. It changes when systems call each other back. |
| **phase** | `poppyProtocolPhase`: the protocol step. The tag at the start of the message is the readable form of the same thing. |

| Arrow | Meaning |
|-------|---------|
| `→` | The caller sent a request |
| `←` | The caller got the response (with HTTP status and time taken) |
| `⇐` | The receiving system describes what it did with the request |
| `⇒` | A system starts a reverse call back toward its caller (MCP sampling, A2A WELCOME) |

You will see `[AUTH-TOKEN-VERIFY] ✔ Bearer token verified … sub=user:alex.rivera act=agent:muse-atlas aud=[…]`
before every protected request is handled. It shows, at that hop, **who** the request is for (`sub`),
**which agent** is acting for them (`act`) and **which system** the token is valid for (`aud`).

### 2.3 Bootstrap: login and planning

This is the first trace, before any scenario banner.

| What happens | Find this in the log |
|--------------|----------------------|
| A session opens | `[SESSION-STATE] Muse Atlas session sess-… opened for goal: …` |
| Muse Atlas finds the identity provider | `[AUTH-AUTHORIZE] Discovered IdP 'https://idp.poppy.local' (POPPY 1.0), PKCE methods [S256]` |
| The user logs in and consents (simulated) | `[AUTH-AUTHORIZE] User 'Alex Rivera' authenticated and granted consent …` |
| The login code is swapped for tokens, with PKCE checked | `[AUTH-TOKEN-ISSUE] PKCE code_verifier matches code_challenge`, then `Issued user delegation grant …` |
| The identity token is checked | `[AUTH-TOKEN-VERIFY] id_token verified (signature via JWKS, iss, aud, nonce)` |
| The goal becomes three intents | `[AGENT-PLAN] Plan intent-1 [MCP] …`, `intent-2 [WEB] …`, `intent-3 [A2A] …` |
| Session state moves forward | `[SESSION-STATE] CREATED → AUTHENTICATING → AUTHENTICATED → PLANNING → EXECUTING` |

The token from login is the user's **delegation grant**. Muse Atlas never sends it to the other
systems. For each one it exchanges the grant for a narrower token (see `[AUTH-TOKEN-EXCHANGE]` at the
start of each scenario).

### 2.4 What to look for: Agent → MCP

**In plain words:** an MCP server is a toolbox an agent can plug into. Muse Atlas connects, asks what
tools, data and prompt templates it offers, uses them to research the trip, and closes the
connection. One tool needs text written by an AI model, so the *server* asks Muse Atlas to write it
using Muse Atlas's own model. That request is called **sampling**.

| # | What happens | Find this in the log | Why it matters |
|---|--------------|----------------------|----------------|
| 1 | Get a token that only works for the MCP server, with only MCP scopes | `[AUTH-TOKEN-EXCHANGE] Exchanging delegation grant for audience 'mcp://atlas-knowledge' with least-privilege scopes [mcp:…]` | Least privilege: this token is useless against the website or the peer agent |
| 2 | Open an MCP session | `[MCP-INITIALIZE] → initialize (protocol 2025-06-18, offering client capabilities [roots, sampling, experimental])` and `⇐ … → session mcp-…` | The server hands back an `Mcp-Session-Id` that all later calls carry |
| 3 | Confirm the session is ready | `⇐ notification 'notifications/initialized' - session mcp-… is now operational` | Standard MCP lifecycle: no operations happen before this |
| 4 | Agree on what both sides support | `[CAPABILITY-NEGOTIATE] Negotiated with 'atlas-knowledge-mcp': agreed=[tools, resources, prompts, logging]` | Muse Atlas stops if a capability it requires is missing |
| 5 | Discover tools | `[MCP-TOOL-DISCOVERY] ⇐ tools/list → 3 tools advertised`, then one `• tool '…'` line per tool | Tools describe their own inputs, so the agent knows how to call them |
| 6 | Read data (a resource) | `[MCP-RESOURCE-READ] ⇐ resources/read poppy://atlas/user/preferences (scoped to user:alex.rivera)` | The server returns data for the user named in the token, not for the agent |
| 7 | Fetch a prompt template | `[MCP-PROMPT-GET] ← rendered prompt: "Plan 3 days in Lisbon for Alex Rivera. …"` | Servers can ship reusable prompts |
| 8 | Call tools | `[MCP-TOOL-EXEC] → tools/call 'weather.forecast' with {…}`, `⇐ executing tool … for user:alex.rivera (actor agent:muse-atlas)`, `← 'weather.forecast' result: …` | You see both sides of every call: what was asked, who it ran for, and what came back |
| 9 | The server asks Muse Atlas to generate text (sampling) | The who→whom column flips to `atlas-knowledge-mcp → poppy-idp` (`Issued service-identity token …`), then `atlas-knowledge-mcp → muse-atlas` (`[MCP-SAMPLING] ⇒ sampling/createMessage …`, `Human-in-the-loop policy: … auto-approved`, `Reasoning model 'muse-reasoner-sim-1' produced …`) | A reverse call inside a tool call. The server authenticates as itself, and Muse Atlas keeps control of its model |
| 10 | Close the session | `[MCP-SHUTDOWN] ⇐ session mcp-… terminated by client`, then `MCP flow complete - 5 facts ingested into session context` | The facts (weather, events, preferences, prompt, itinerary) are now in session memory |

**Worth noticing:**
- Every MCP request is followed by `[AUTH-TOKEN-VERIFY] ✔ …` on the server side. Each JSON-RPC
  method also needs its own scope. `tools/call` needs `mcp:tools.execute`, for example.
- Sampling here uses a callback URL instead of MCP's streaming channel. See
  [MCP alignment](#mcp-mcp) for why.

### 2.5 What to look for: Web Browsing Engine

**In plain words:** Muse Atlas visits a website the way a well-behaved person would. It reads the
site's rules for agents first, only opens pages it's allowed to, reads the structured data hidden in
each page, picks the best museum, and fills in the booking form. It records exactly what personal
data it shared.

| # | What happens | Find this in the log | Why it matters |
|---|--------------|----------------------|----------------|
| 1 | Get a token for the website only | `[AUTH-TOKEN-EXCHANGE] … audience 'https://lisbon-museums.example' … [web:browse web:interact]` | `web:interact` is needed to submit forms; browsing alone needs less |
| 2 | Read the site's agent rules | `[WEB-POLICY-CHECK] Site policy for https://lisbon-museums.example: agentsWelcome=true, allow=[…], disallow=[…], crawl-delay=150ms, …` | The site says what agents may read and do, in addition to `robots.txt` |
| 3 | Agree on supported features | `[CAPABILITY-NEGOTIATE] Negotiated with 'lisbon-museums.example': agreed=[structured-data:json-ld, open-graph, agent-forms, bearer-auth]` | Muse Atlas checks that the site offers machine-readable data and agent-operable forms |
| 4 | Fetch the home page | `[WEB-BROWSE-FETCH] ⇐ serving / (declared Poppy-Intent: "research:museums")` and `Fetched /sites/lisbon-museums/ → 200 …` | Every request states its purpose in a `Poppy-Intent` header |
| 5 | Pull structure out of the page | `[WEB-DOM-EXTRACT] DOM of 'Lisbon Museums - Official Visitor Guide': 4 headings, 7 links (4 allowed by policy), JSON-LD [WebSite], …` | Real HTML parsing (jsoup): titles, links, JSON-LD, OpenGraph tags, forms |
| 6 | Obey the rules | `[WEB-POLICY-CHECK] Skipping link 'Members lounge' → … (DISALLOWED)`, `'Staff' → … (DISALLOWED)`, `'Partner tours' → https://partners.example.org/tours (OFF_SITE)` | The agent never opens pages the site forbids or links that leave the site |
| 7 | Visit each museum page | `[WEB-NAVIGATE] Navigating to 'Museu do Azulejo Atlântico'`, then a `[WEB-BROWSE-FETCH]` and `[WEB-DOM-EXTRACT] … JSON-LD [Museum] … 1 form(s)` for each | Pages carry schema.org `Museum` data: address, hours, rating |
| 8 | Compare and choose | `[WEB-METADATA-INGEST]   candidate … ★4.8 (2140 reviews) …` (one per museum), then `Selected 'Museu do Azulejo Atlântico' (★4.8, highest rated) …` | The choice is stored in session memory with its source |
| 9 | Fill the booking form | `[WEB-INTERACT] Form filled from semantic hints; personal data disclosed under consented scopes (profile, email): [user.name, user.email]` | Fields are matched by `data-poppy-field` hints, not guessed. Shared personal data is listed. |
| 10 | Submit it | `[WEB-INTERACT] Submitting form 'timed-entry' (reserve-ticket) → POST …/reserve`, then on the site side `⇐ timed-entry booked: … booked by agent:muse-atlas on behalf of user:alex.rivera` | The site knows both the person and the agent behind the booking |
| 11 | Read the confirmation | `[WEB-INTERACT] Booking confirmed: LM-… at …T10:00 (https://schema.org/ReservationConfirmed)` | The confirmation page's schema.org `Reservation` is stored, and scenario 3 uses its date |

**Worth noticing:**
- Fetches are spaced at least 150 ms apart because the site's policy asks for it (scenario 2 takes
  noticeably longer than scenario 1 because of this).
- Each booking form contains a single-use token, so a replayed submission is rejected.

### 2.6 What to look for: Agent → Agent (A2A)

**In plain words:** Muse Atlas finds another agent (Orion Concierge), checks it can book restaurants,
and sets up a private encrypted channel with it. It hands over the dinner booking with only the
details needed, waits while Orion works on it, collects the result, and closes the channel.

| # | What happens | Find this in the log | Why it matters |
|---|--------------|----------------------|----------------|
| 1 | Find the other agent | `[A2A-DISCOVERY] Discovered peer 'Orion Concierge' (agent://orion-concierge) - POPPY [1.0], skills [dining.reserve, tour.book], …` | The peer publishes an *agent card*: who it is, what it can do, what auth it needs |
| 2 | Agree on capabilities | `[CAPABILITY-NEGOTIATE] … agreed=[task.delegation, task.status-polling, secure-messaging.x25519-a256gcm] (unused peer capabilities: [task.streaming, payments.escrow])` | Only what both sides support is used |
| 3 | Get a token for that agent | `[AUTH-TOKEN-EXCHANGE] … audience 'agent://orion-concierge' … [a2a:handshake a2a:message a2a:delegate]` | The peer refuses tokens that don't name an acting agent (`act`) |
| 4 | Say hello and agree on a key | `[A2A-HANDSHAKE] → HELLO …`, `⇐ HELLO from agent://muse-atlas … acting for user:alex.rivera`, `⇒ WELCOME channel ch-… - channel key fingerprint <X>`, `← WELCOME channel ch-… key confirmation ✔, fingerprint <X>` | **The two fingerprints match.** Both sides derived the same secret key without ever sending it. |
| 5 | Hand over the task | `[SESSION-STATE] EXECUTING → DELEGATING`, then `[A2A-TASK-DELEGATE] Delegating 'dining.reserve' with context fields [date, time, partySize, district, …] (email & full preferences withheld - data minimisation)` | The request is built from facts found in scenarios 1 and 2, and only the needed ones are shared |
| 6 | Send it encrypted | `→ sealed envelope … seq=1 [TASK_DELEGATE] (… B ciphertext)`, then `⇐ envelope … seq=1 decrypted & authenticated (AES-256-GCM, AAD-bound header)` | Every message is encrypted and numbered, so changed or replayed messages are rejected |
| 7 | Orion works on it | `[SESSION-STATE] DELEGATING → AWAITING_PEER`, then lines from `orion-concierge → orion-booking-backend`: `Task … SUBMITTED → WORKING`, `Booking backend confirmed Taberna da Luz …`, `WORKING → COMPLETED` | The peer's work runs on its own thread but keeps the same trace and session |
| 8 | Muse Atlas checks progress | `[A2A-TASK-STATUS] → sealed envelope … seq=2 [TASK_STATUS_QUERY]` … `← reply seq=… TASK_STATUS WORKING`, until `TASK_RESULT COMPLETED` | Polling over the same encrypted channel; sequence numbers keep rising |
| 9 | Collect the result | `[A2A-TASK-RESULT] Task … COMPLETED: Taberna da Luz on … at 19:30 (6 min walk), confirmation ORN-…`, then `[SESSION-STATE] AWAITING_PEER → EXECUTING` | The dinner is on the same evening as the museum ticket, near the museum |
| 10 | Close the channel | `[A2A-CLOSE] Channel ch-… closed at initiator's request; key material discarded` | Keys are not kept after the conversation |

### 2.7 The final report

After the last scenario, the session moves to `COMPLETED` and the report prints:

- one line per scenario with pass/fail, duration, number of trace events and the full `traceId`
- the key results (museum, ticket, restaurant, confirmation codes)
- **Context memory provenance**: every fact Muse Atlas collected and the system it came from
- ready-to-paste commands for inspecting this exact run

### 2.8 Look at the simulated systems in a browser

While the server runs, open these:

| System | URL | Look for |
|--------|-----|----------|
| Website | http://localhost:8080/sites/lisbon-museums/ | View source: the JSON-LD block and the links the agent skipped |
| A museum page | http://localhost:8080/sites/lisbon-museums/museums/azulejo-atlantico | View source: the booking form's `data-poppy-action` and `data-poppy-field` hints |
| Website agent policy | http://localhost:8080/sites/lisbon-museums/.well-known/poppy-agent.json | The allow/disallow rules from step 2 of the web flow |
| Peer agent card | http://localhost:8080/peers/orion/.well-known/poppy-agent-card.json | Skills, capabilities and auth requirements from step 1 of the A2A flow |
| Identity provider | http://localhost:8080/.well-known/openid-configuration | Supported grant types, including token exchange |

### 2.9 Inspect traces through the API

Run these in a second terminal while the server runs:

```bash
# Scenario names and trace IDs from the last run
curl -s localhost:8080/api/demo/report | jq '.scenarios[] | {name, traceId, traceEvents}'

# Only the A2A handshake, hop by hop
TRACE=$(curl -s localhost:8080/api/demo/report | jq -r '.scenarios[2].traceId')
curl -s "localhost:8080/api/traces/$TRACE?phase=A2A_HANDSHAKE" | jq -r '.[] | "\(.sourceAgent) → \(.targetSystem): \(.message)"'

# Everything the peer agent did in that trace
curl -s "localhost:8080/api/traces/$TRACE?system=orion-concierge" | jq -r '.[].message'

# The session's state history and what it remembered
SESSION=$(curl -s localhost:8080/api/demo/report | jq -r .sessionId)
curl -s localhost:8080/api/sessions/$SESSION | jq '{state, transitions: [.transitions[] | "\(.from) → \(.to)"], context: (.context | keys)}'

# Run everything again in a new session
curl -s -X POST localhost:8080/api/demo/run | jq '{success, scenarios: [.scenarios[] | {name, success}]}'
```

| Endpoint | Shows |
|----------|-------|
| `GET /api/traces` | Every trace: id, session, event count, start and end, events per phase |
| `GET /api/traces/{traceId}` | The full ordered event timeline for one trace |
| `GET /api/traces/{traceId}?phase=A2A_HANDSHAKE` | Filter by phase |
| `GET /api/traces/{traceId}?system=orion-concierge` | Filter by system (as source or target) |
| `GET /api/traces/{traceId}/exchanges` | Every HTTP call in the trace: method, URL, headers, bodies, status, cookies, timing (secrets masked) |
| `GET /api/exchanges/{exchangeId}` | One HTTP call, by the `exchangeId` found on trace events |
| `GET /api/sessions` / `GET /api/sessions/{id}` | Session state, transition history, negotiated capabilities, token audiences, context memory with sources |
| `POST /api/demo/run` / `GET /api/demo/report` | Re-run all scenarios in a new session / fetch the last report |
| `POST /api/demo/run/{flow}` | Run one flow (`mcp`, `web` or `a2a`) after login, in a new session |

These endpoints return exactly the events that went to the console and the JSON file.

### 2.10 Query the JSON log

`logs/poppy-trace.jsonl` holds one JSON object per line. The five MDC attributes and the structured
details (tool name, arguments, HTTP status, duration, channel id, key fingerprint…) are separate
fields:

```json
{"@timestamp":"…","message":"[MCP-TOOL-EXEC] → tools/call 'weather.forecast' with {month=March, city=Lisbon}",
 "logger_name":"com.museatlas.poppy.mcp.client.McpClientGateway","level":"INFO",
 "traceId":"5bedff29f9203a5f06a2cd955a14b10c","sessionId":"sess-c8215be8",
 "sourceAgent":"muse-atlas","targetSystem":"atlas-knowledge-mcp","poppyProtocolPhase":"MCP_TOOL_EXEC",
 "tool":"weather.forecast","arguments":{"month":"March","city":"Lisbon"}}
```

Useful `jq` recipes (replace `<traceId>` and `<sessionId>` with values from your report):

```bash
LOG=logs/poppy-trace.jsonl
# 1. Timeline of one scenario
jq -r 'select(.traceId=="<traceId>") | [."@timestamp"[11:23], .sourceAgent, .targetSystem, .message] | @tsv' $LOG

# 2. Only the handshake of the A2A trace
jq -c 'select(.traceId=="<traceId>" and .poppyProtocolPhase=="A2A_HANDSHAKE") | {sourceAgent, targetSystem, message}' $LOG

# 3. Every MCP tool invocation with its arguments, across all runs
jq -c 'select(.poppyProtocolPhase=="MCP_TOOL_EXEC" and .tool) | {traceId, tool, arguments}' $LOG

# 4. Who acted for whom: every verified bearer token
jq -c 'select(.poppyProtocolPhase=="AUTH_TOKEN_VERIFY" and .sub) | {targetSystem, sub, act, aud, scope}' $LOG

# 5. Session state machine for one session
jq -r 'select(.sessionId=="<sessionId>" and .poppyProtocolPhase=="SESSION_STATE" and .from) | "\(.from) → \(.to)  \(.reason)"' $LOG

# 6. Slowest HTTP hops (response events carry httpStatus + durationMs)
jq -c -s 'map(select(.httpStatus)) | sort_by(-.durationMs) | .[:5][] | {durationMs, httpStatus, url, phase: .poppyProtocolPhase}' $LOG

# 7. Event count per phase (a quick protocol shape check)
jq -r '.poppyProtocolPhase // empty' $LOG | sort | uniq -c | sort -nr

# 8. Check the A2A key agreement: both sides log the same fingerprint
jq -r 'select(.poppyProtocolPhase=="A2A_HANDSHAKE" and .keyFingerprint) | "\(.logger_name|split(".")|last): \(.keyFingerprint)"' $LOG
```

### 2.11 Experiments

| Try this | What you'll see |
|----------|-----------------|
| Change the goal: `./mvnw spring-boot:run -Dspring-boot.run.arguments="--poppy.demo.user-goal='Plan a 2-day cultural trip to Lisbon in April and book dinner after a museum visit'"` | `prompts/get 'trip-brief' {… days=2}`, an April ticket date, and the dinner booked for that same April evening |
| Run the security tests: `./mvnw test -Dtest=SecurityEnforcementTest` | All 7 pass. The log shows each rejection: `✘ Token audience [https://lisbon-museums.example] does not include 'mcp://atlas-knowledge'`, `✘ tools/call denied: token lacks scope 'mcp:tools.execute'`, `✘ replayed envelope seq=1 rejected`, `✘ POPPY envelope failed authentication (AEAD tag mismatch)` and `OAuth error invalid_target`. The missing-token (401) and missing-`web:interact` (403) cases are stopped by Spring Security before any handler runs, so they have no `✘` line. |
| In `McpChannelHandler.handle`, remove `PoppyScopes.MCP_TOOLS_EXECUTE` from the token's scope list and rerun | The MCP server logs `✘ tools/call denied: token lacks scope 'mcp:tools.execute'`. Scenario 1 fails with `-32001 insufficient_scope`. Scenarios 2 and 3 still run. |
| Add `"/museums/*"` to the site's `disallow` list in `LisbonMuseumsSiteController.policy` and rerun | Every museum link is skipped as `DISALLOWED`, and scenario 2 fails with `no museum pages are permitted by the site's agent policy`. Scenario 3 still runs and falls back to the planned date. |

---

## 3. Developer guide: from log line to code

### 3.1 How to find the code behind any log line

1. **Search for the message text.** Every message is a literal string in the code, so
   `grep -rn "WELCOME channel" src/main/java` lands on the exact line that logged it.
2. **Use the logger name.** In the JSON log, `logger_name` is the class that wrote the line.
3. **Match the step numbers.** The three channel handlers (`McpChannelHandler`, `WebChannelHandler`,
   `A2AChannelHandler`) are written as numbered comments, `// 1. …`, `// 2. …`. The tables below give
   the handler step for each log tag.

All paths below are relative to `src/main/java/com/museatlas/poppy/`.

### 3.2 What happens on every HTTP hop

Every call between systems goes through the same path. Once you know it, all three flows read the
same way:

```
CALLER                                                         RECEIVER
──────                                                         ────────
handler code opens TraceContext.route(...) / .phase(...)       (sets sourceAgent, targetSystem, phase in the MDC)
      │
      ▼
RestClient bean  ── transport/TransportConfig.poppyRestClient
      │
      ▼
PoppyClientInterceptor.intercept   adds traceparent + Poppy-* headers, logs "→ POST /…"
      │  HTTP
      ▼
                                   observability/PoppyTraceFilter.doFilterInternal
                                       copies headers into the MDC, sets targetSystem via systemFor(path)
                                          │
                                          ▼
                                   security/SecurityConfig.poppySecurity  (JWT signature, issuer, expiry, coarse scopes)
                                   security/LoggingJwtAuthenticationConverter.convert  logs "[AUTH-TOKEN-VERIFY] ✔ …"
                                          │
                                          ▼
                                   controller method → security/AudienceGuard.requireAudience / requireScope
                                          │
      ◄───────────────────────────────────┘ response
PoppyClientInterceptor.intercept   logs "← 200 /… (n ms)"
```

Every log line is written with `observability/PoppyLog.of(logger, phase)`, which adds the `[TAG]`
prefix and the structured fields. Logback then sends it to the console, the JSON file and
`observability/TraceRecorder.record` (which backs `/api/traces`).

### 3.3 Run orchestration

| Log line | Code |
|----------|------|
| Header box, `▶ BOOTSTRAP …` | `simulation/DemoSimulationRunner.run` (started by `onReady` when the app is ready, or by `POST /api/demo/run[/{flow}]` via `DemoController`) |
| `▶ SCENARIO n …` banner and numbered narrative | `simulation/DemoScenario.run` → `banner`; the narrative text comes from each subclass (`AgentToMcpScenario`, `AgentToWebsiteScenario`, `AgentToAgentScenario`) |
| `[AGENT-ROUTER] Routing intent-n …` | `DemoScenario.run` → `core/MuseAtlasAgent.dispatch` → `core/MessageRouter.route`, which calls the channel's `ChannelHandler.handle` |
| `✔ Scenario n … PASSED` | `DemoScenario.run`, after checking `expectedContext()` is in session memory |
| Final report box | `DemoSimulationRunner.finish` → `summary` |

### 3.4 Bootstrap code map

| Log tag / line | Muse Atlas side (caller) | Receiving side |
|----------------|--------------------------|----------------|
| `[SESSION-STATE] … session … opened` | `core/MuseAtlasAgent.openSession` → `core/SessionManager.open` | — |
| `[AUTH-AUTHORIZE] Discovered IdP …` | `security/client/AgentCredentialManager.authenticateUser` → `runAuthorizationCodeFlow` (step 1) | `security/IdentityProviderController.discovery` |
| `[AUTH-AUTHORIZE] User '…' authenticated and granted consent …` | `runAuthorizationCodeFlow` (step 2: builds the PKCE request, reads the redirect) | `IdentityProviderController.authorize` → `security/PoppyTokenService.authorize` |
| `[AUTH-TOKEN-ISSUE] PKCE … matches` / `Issued user delegation grant …` | `runAuthorizationCodeFlow` (step 3) → `security/client/OAuthTokenClient.authorizationCode` | `IdentityProviderController.token` → `PoppyTokenService.redeemAuthorizationCode` |
| `[AUTH-TOKEN-VERIFY] id_token verified …` | `AgentCredentialManager.verifyIdToken` | `IdentityProviderController.jwks` (public keys) |
| `[AGENT-PLAN] Plan intent-n …` | `core/MuseAtlasAgent.plan` → `core/ReasoningEngine.understand` | — |

### 3.5 Agent → MCP code map

| Log tag | Handler step | Muse Atlas side (caller) | MCP server side |
|---------|--------------|--------------------------|-----------------|
| `[AUTH-TOKEN-EXCHANGE]` | 1 | `mcp/client/McpChannelHandler.handle` → `security/client/AgentCredentialManager.delegatedToken` → `OAuthTokenClient.exchange` | `security/IdentityProviderController.token` → `security/PoppyTokenService.exchange` |
| `[MCP-INITIALIZE]` | 2 | `mcp/client/McpClientGateway.connect` (sends `initialize`, then `notifications/initialized`) | `mcp/server/AtlasKnowledgeMcpServer.handle` → `initialize` (creates the `McpServerSession`) |
| `[CAPABILITY-NEGOTIATE]` | 2 | `core/CapabilityNegotiator.negotiate` | — |
| `[MCP-TOOL-DISCOVERY]` | 3 | `McpClientGateway.listTools` → `rpc` | `AtlasKnowledgeMcpServer.handle` (scope check via `METHOD_SCOPES`) → `dispatch` → `mcp/server/McpToolCatalog.tools` |
| `[MCP-RESOURCE-READ]` | 4 | `McpClientGateway.listResources`, `readResource` | `dispatch` → `McpToolCatalog.resources`, `read` |
| `[MCP-PROMPT-GET]` | 4 | `McpClientGateway.getPrompt` | `dispatch` → `McpToolCatalog.prompts`, `prompt` |
| `[MCP-TOOL-EXEC]` | 5, 6 | `McpClientGateway.callTool` | `dispatch` → `McpToolCatalog.call` → `weather`, `events`, `itinerary` |
| `[AUTH-TOKEN-ISSUE]` inside the tool call | 6 | — | `mcp/server/McpSamplingClient.serviceToken` → `OAuthTokenClient.clientCredentials` → `PoppyTokenService.clientCredentials` |
| `[MCP-SAMPLING]` | 6 | Receives the callback: `mcp/client/McpSamplingCallbackController.sample` → `core/ReasoningEngine.complete` | Starts it: `McpToolCatalog.itinerary` → `McpSamplingClient.createMessage` |
| `[MCP-SHUTDOWN]` | 7 | `McpClientGateway.close` | `AtlasKnowledgeMcpServer.terminate` |
| Facts stored | 4–6 | `core/AgentSession.remember`, called from `McpChannelHandler.handle` | — |

### 3.6 Web Browsing Engine code map

| Log tag | Handler step | Muse Atlas side (caller) | Website side |
|---------|--------------|--------------------------|--------------|
| `[AUTH-TOKEN-EXCHANGE]` | before 1 | `web/client/WebChannelHandler.handle` → `AgentCredentialManager.delegatedToken` | `PoppyTokenService.exchange` |
| `[WEB-POLICY-CHECK]` Site policy … | 1 | `web/client/WebBrowsingEngine.discoverPolicy` | `web/site/LisbonMuseumsSiteController.policy`, `robots` |
| `[CAPABILITY-NEGOTIATE]` | 1 | `WebChannelHandler.handle` → `CapabilityNegotiator.negotiate` | — |
| `[WEB-BROWSE-FETCH]` | 2, 3 | `WebBrowsingEngine.fetch` (waits in `politeDelay`, sets agent headers) | `LisbonMuseumsSiteController.index`, `museum` |
| `[WEB-DOM-EXTRACT]` | 2, 3 | `WebBrowsingEngine.extract` (jsoup) | — |
| `[WEB-POLICY-CHECK]` Skipping link … | 2 | `WebBrowsingEngine.extract` → `decide` (allow/disallow/off-site rules) | — |
| `[WEB-NAVIGATE]` | 3 | `WebChannelHandler.handle` (loop over allowed `/museums/` links) | — |
| `[WEB-METADATA-INGEST]` | 4 | `WebChannelHandler.handle` (rank by rating) → `AgentSession.remember` | — |
| `[WEB-INTERACT]` Form filled … | 5 | `WebChannelHandler.fillForm` | — |
| `[WEB-INTERACT]` Submitting / booked | 5 | `WebBrowsingEngine.submit` | `SecurityConfig.poppySecurity` (needs `SCOPE_web:interact`) → `LisbonMuseumsSiteController.reserve` (audience and single-use form token check) |
| `[WEB-INTERACT]` Booking confirmed | 5 | `WebBrowsingEngine.extract` on the confirmation page → `AgentSession.remember("museum.ticket", …)` | — |

### 3.7 Agent → Agent (A2A) code map

| Log tag | Handler step | Muse Atlas side (initiator) | Orion Concierge side (peer) |
|---------|--------------|-----------------------------|-----------------------------|
| `[A2A-DISCOVERY]` | 1 | `a2a/client/A2AChannelHandler.handle` → `a2a/client/A2AProtocolService.discover` | `a2a/peer/OrionConciergeAgentController.card` |
| `[CAPABILITY-NEGOTIATE]` | 2 | `core/CapabilityNegotiator.negotiate` | — |
| `[AUTH-TOKEN-EXCHANGE]` | 3 | `AgentCredentialManager.delegatedToken` | `PoppyTokenService.exchange` |
| `[A2A-HANDSHAKE]` | 4 | `A2AProtocolService.handshake`, using `transport/SecureChannelCrypto.generateEphemeralKeyPair`, `deriveChannelKey`, `keyConfirmation`, `fingerprint` | `OrionConciergeAgentController.handshake` (needs an `act` claim; derives the same key) |
| `[A2A-TASK-DELEGATE]` | 5 | `A2AChannelHandler.handle` → `delegationInput` (picks the shared fields) → `A2AProtocolService.send` → `transport/SecureEnvelopeCodec.seal` | `OrionConciergeAgentController.message` (channel, sender, replay and decryption checks via `SecureEnvelopeCodec.open`) → `delegate` → `a2a/peer/OrionTaskEngine.submit` |
| `[A2A-TASK-STATUS]` peer task progress | 6 | — | `OrionTaskEngine.transition` and `complete`, on the `orion-worker` thread (MDC carried over by `TraceContext.propagating`) |
| `[A2A-TASK-STATUS]` polling | 6 | `A2AChannelHandler.handle` (poll loop) → `A2AProtocolService.send` | `OrionConciergeAgentController.message` → `status` |
| `[A2A-TASK-RESULT]` | 6 | `A2AChannelHandler.handle` → `AgentSession.remember("dining.reservation", …)` | — |
| `[A2A-CLOSE]` | 7 | `A2AChannelHandler.handle` → `A2AProtocolService.send` | `OrionConciergeAgentController.message` (`CHANNEL_CLOSE` branch) |

### 3.8 Where each state transition is triggered

**Muse Atlas session** (`core/SessionState`; every change goes through `core/AgentSession.transition`,
which rejects illegal moves using `SessionState.canTransitionTo` and logs `[SESSION-STATE]`):

| Transition | Triggered in |
|------------|--------------|
| `→ CREATED` | `AgentSession` constructor, via `MuseAtlasAgent.openSession` |
| `CREATED → AUTHENTICATING → AUTHENTICATED` | `core/MuseAtlasAgent.authenticate` |
| `AUTHENTICATED → PLANNING → EXECUTING` | `core/MuseAtlasAgent.plan` |
| `EXECUTING → DELEGATING` | `a2a/client/A2AChannelHandler.handle`, step 5 |
| `DELEGATING → AWAITING_PEER` | `A2AChannelHandler.handle`, after the task is accepted |
| `AWAITING_PEER → EXECUTING` | `A2AChannelHandler.handle`, after the result arrives |
| `EXECUTING → COMPLETED` (or `FAILED`) | `MuseAtlasAgent.complete`, called from `simulation/DemoSimulationRunner.finish` |
| `AUTHENTICATING → FAILED` | `MuseAtlasAgent.authenticate`, when login throws |

**Peer task** (`protocol/a2a/TaskState`): `SUBMITTED` in `a2a/peer/OrionTaskEngine.submit`,
`→ WORKING` and `→ COMPLETED` in `OrionTaskEngine.transition`, the latter called from `complete`.

**MCP connection**: created in `AtlasKnowledgeMcpServer.initialize`, made operational by the
`notifications/initialized` branch of `AtlasKnowledgeMcpServer.handle`, removed in `terminate`.

**A2A channel**: created in `OrionConciergeAgentController.handshake`, closed in the `CHANNEL_CLOSE`
branch of `message`.

### 3.9 Cross-cutting pieces

| Concern | Where |
|---------|-------|
| Phase names and `[TAG]` text | `observability/PoppyPhase` |
| Setting and restoring MDC values | `observability/TraceContext` (`begin`, `route`, `phase`, `propagating`) |
| Tagged, structured log calls | `observability/PoppyLog` |
| Outgoing trace headers, `→`/`←` lines | `transport/PoppyClientInterceptor` |
| Incoming trace headers → MDC | `observability/PoppyTraceFilter` |
| Console and JSON log format | `src/main/resources/logback-spring.xml` |
| In-memory trace store and `/api/traces` | `observability/TraceRecorder`, `observability/TraceController` |
| Which endpoint needs which token | `security/SecurityConfig` (coarse rules), `security/AudienceGuard` (audience and per-operation scope) |
| Scope and audience names | `security/PoppyScopes` |
| Client registrations, token lifetimes | `src/main/resources/application.yml` (`poppy.auth.*`), bound by `security/PoppyAuthProperties` |
| Loopback URLs of each system | `transport/PoppyEndpoints` |

### 3.10 Suggested reading order

1. `simulation/DemoSimulationRunner.runAll`: the whole run on one screen.
2. `core/MuseAtlasAgent`: `authenticate`, `plan` and `dispatch`, then `core/MessageRouter.route`.
3. One flow end to end, following its code map above: start with `McpChannelHandler.handle`, then
   `WebChannelHandler.handle`, then `A2AChannelHandler.handle`.
4. The hop path in section 3.2: `PoppyClientInterceptor`, `PoppyTraceFilter`, `SecurityConfig`,
   `LoggingJwtAuthenticationConverter`.
5. Security in depth: `AgentCredentialManager`, then `PoppyTokenService`.
6. The tests in `src/test/java`: `EndToEndSimulationTest` shows what a correct trace must contain,
   and `SecurityEnforcementTest` shows each rejection path.

---

## 4. Reference

### Project layout

```
src/main/java/com/museatlas/poppy
├── core/            Muse Atlas agent core: orchestrator, session state machine, context memory,
│                    capability negotiation, intent routing, deterministic reasoning engine
├── protocol/        Protocol DTOs, no behaviour
│   ├── mcp/         JSON-RPC request/response, MCP constants, tool descriptors
│   ├── a2a/         AgentCard, HandshakeRequest/Response, A2AMessage, TaskState
│   └── web/         AgentAccessPolicy, PageSnapshot, DomExtraction
├── security/        Simulated IdP (controller + token service), resource-server config,
│   │                audience/scope guard, verified-token logging
│   └── client/      Muse Atlas OAuth client: PKCE login, id_token check, token exchange cache
├── transport/       Shared RestClient, trace-propagating interceptor, endpoint resolution,
│                    A2A secure-channel crypto and envelope codec
├── mcp/
│   ├── client/      MCP Communication Gateway, sampling-callback endpoint, MCP channel handler
│   └── server/      Simulated MCP server: tool/resource/prompt catalog, sampling client
├── web/
│   ├── client/      Web Browsing Engine (jsoup), web channel handler
│   └── site/        Simulated POPPY-aware website
├── a2a/
│   ├── client/      A2A Protocol Service, A2A channel handler
│   └── peer/        Simulated peer agent "Orion Concierge" and its task engine
├── observability/   PoppyPhase, TraceContext (MDC), PoppyLog (tagged + structured),
│                    PoppyTraceFilter (server side), TraceRecorder + /api/traces
└── simulation/      Demo runner, the three scenarios, report, /api/demo
```

Dependency direction: `simulation → core → (ChannelHandler) ← mcp|web|a2a → transport/security → protocol`.
The core never makes HTTP calls. It hands each `AgentIntent` to the `MessageRouter`, which picks the
`ChannelHandler` for that channel. To add a channel, add a module that implements `ChannelHandler`.

### POPPY 1.0 alignment

#### Protocol phases → log tags

Each log line sets `poppyProtocolPhase` to the enum name and starts with the tag
(`observability/PoppyPhase.java`).

| Domain | Phase (MDC value) | Tag prefix |
|--------|-------------------|------------|
| Core | `SESSION_STATE`, `AGENT_PLAN`, `INTENT_ROUTING`, `CAPABILITY_NEGOTIATION` | `[SESSION-STATE]` `[AGENT-PLAN]` `[AGENT-ROUTER]` `[CAPABILITY-NEGOTIATE]` |
| Auth | `AUTH_AUTHORIZE`, `AUTH_TOKEN_ISSUE`, `AUTH_TOKEN_EXCHANGE`, `AUTH_TOKEN_VERIFY` | `[AUTH-AUTHORIZE]` `[AUTH-TOKEN-ISSUE]` `[AUTH-TOKEN-EXCHANGE]` `[AUTH-TOKEN-VERIFY]` |
| MCP | `MCP_INITIALIZE`, `MCP_TOOL_DISCOVERY`, `MCP_RESOURCE_READ`, `MCP_PROMPT_GET`, `MCP_TOOL_EXEC`, `MCP_SAMPLING`, `MCP_SHUTDOWN` | `[MCP-INITIALIZE]` … `[MCP-TOOL-EXEC]` … `[MCP-SHUTDOWN]` |
| Web | `WEB_POLICY_CHECK`, `WEB_BROWSE_FETCH`, `WEB_DOM_EXTRACT`, `WEB_NAVIGATE`, `WEB_INTERACT`, `WEB_METADATA_INGEST` | `[WEB-POLICY-CHECK]` `[WEB-BROWSE-FETCH]` … |
| A2A | `A2A_DISCOVERY`, `A2A_HANDSHAKE`, `A2A_SECURE_MESSAGE`, `A2A_TASK_DELEGATE`, `A2A_TASK_STATUS`, `A2A_TASK_RESULT`, `A2A_CLOSE` | `[A2A-DISCOVERY]` `[A2A-HANDSHAKE]` … |

#### Transport headers (`protocol/PoppyHeaders.java`)

| Header | Purpose |
|--------|---------|
| `traceparent` | W3C trace context. Carries `traceId` across every hop. |
| `Poppy-Version` | Protocol version (`1.0`) |
| `Poppy-Session-Id` | Muse Atlas session; becomes `sessionId` on the receiving side |
| `Poppy-Source-Agent` | Calling system; becomes `sourceAgent` on the receiving side |
| `Poppy-Phase` | Caller's phase; becomes `poppyProtocolPhase` on the receiving side |
| `Poppy-Agent-Id`, `Poppy-Intent` | Web binding: agent identity and declared purpose of each request |
| `Mcp-Session-Id`, `MCP-Protocol-Version` | MCP Streamable HTTP session semantics |

#### OAuth 2.0 / OIDC profile (`security/`)

| Concern | Implementation |
|---------|----------------|
| Discovery | `GET /.well-known/openid-configuration` with POPPY members `poppy_version`, `poppy_delegation_scope`, `poppy_actor_claim` |
| User delegation | Authorization code + **PKCE S256 required**, `state` and `nonce` checked, `id_token` verified via JWKS (`AgentCredentialManager`) |
| Delegation grant | User access token with `aud=agent://muse-atlas` that must carry `poppy:delegate` |
| Per-target tokens | **RFC 8693 token exchange**. Requested scopes must be within both the client's registration and the user's delegated scopes. `aud` is limited to registered resource indicators. `act={"sub":"agent:muse-atlas"}`, nested if already delegated. 5-minute TTL. |
| Service identity | `client_credentials` (the MCP server's sampling callback token: `aud=agent://muse-atlas`, `mcp:sampling.callback`) |
| Resource servers | One Spring Security JWT resource-server chain (RS256, issuer and expiry checks). `AudienceGuard` checks audience and per-operation scope. Every verified token is logged with `sub`, `act`, `aud` and `scope`. |

Scopes are defined in `PoppyScopes`. MCP maps each JSON-RPC method to a scope (`tools/list →
mcp:tools.read`, `tools/call → mcp:tools.execute`, …). A missing scope returns JSON-RPC error
`-32001 insufficient_scope`.

#### MCP (`mcp/`)

- The lifecycle follows MCP `2025-06-18`: `initialize` → `notifications/initialized` → operations →
  HTTP `DELETE` to end the session.
- Supported: `tools/list|call` (with `structuredContent`), `resources/list|read`,
  `prompts/list|get`, `ping`.
- **Documented deviation: how sampling travels.** In Streamable HTTP, a server-initiated
  `sampling/createMessage` rides the SSE stream of the pending POST. This demo uses a *POPPY sampling
  callback* instead. The client advertises
  `capabilities.experimental["poppy/sampling-callback"] = {url, audience}` and the server POSTs the
  identical JSON-RPC message there with its own token. The payload is unchanged; only the carriage
  differs (`McpSamplingClient`).

#### Web-agent binding (`web/`)

- `/.well-known/poppy-agent.json` (`AgentAccessPolicy`) holds allow and disallow globs, crawl delay,
  rate limit, the structured-data formats offered, and interaction requirements (audience, scopes,
  permitted `data-poppy-action`s). It is checked alongside `robots.txt`.
- Agent requests send `User-Agent: MuseAtlas/1.0 (+POPPY/1.0; …)`, `Poppy-Agent-Id`, `Poppy-Intent`,
  and a bearer token.
- Extraction uses jsoup to collect title, meta description, canonical URL, OpenGraph, headings, links
  (each marked ALLOWED, DISALLOWED or OFF_SITE), JSON-LD, and forms with `data-poppy-field` hints.
- Forms are filled from those semantic hints, and every piece of personal data shared is logged.
  Submission needs `web:interact`, the site audience, and a single-use form token.

#### A2A (`a2a/`, `transport/SecureChannelCrypto.java`)

| Element | Implementation |
|---------|----------------|
| Discovery | `/.well-known/poppy-agent-card.json`: id, versions, endpoints, capabilities, skills (input fields), auth requirements |
| Handshake | `HandshakeRequest` (HELLO) and `HandshakeResponse` (WELCOME): version and capability agreement, ephemeral **X25519** keys, nonces |
| Key schedule | `HKDF-SHA256(ikm = ECDH secret, salt = nonceᵢ‖nonceᵣ, info = "POPPY/1.0 A2A channel " + channelId)` gives an AES-256 key. HKDF is checked against the RFC 5869 test vector in the tests. |
| Key confirmation | `HMAC-SHA256(key, "poppy-key-confirm|" + channelId)`, compared in constant time |
| Envelope | `PoppyEnvelope`: clear routing and trace header plus `SecurePayload{alg, seq, iv, ciphertext}`. **AES-256-GCM with the header as AAD**, so a changed header is rejected. |
| Replay protection | Sequence numbers must increase in each direction, and replies must reference the request `messageId` as their `correlationId` |
| Authorization | Delegated token required (`act` present). Scopes `a2a:handshake`, `a2a:message`, `a2a:delegate`. The envelope sender must own the channel. |
| Task lifecycle | `SUBMITTED → WORKING → COMPLETED`, plus `INPUT_REQUIRED`, `FAILED`, `CANCELED` (`TaskState`) |

#### Agent core (`core/`)

- **State machine** (`SessionState`): `CREATED → AUTHENTICATING → AUTHENTICATED → PLANNING →
  EXECUTING ⇄ DELEGATING → AWAITING_PEER → EXECUTING → COMPLETED`, and any state can go to
  `FAILED`. Illegal transitions throw an exception. Each transition is logged as `[SESSION-STATE]`.
- **Context memory** stores each fact with its source (for example
  `museum.selected ← lisbon-museums.example JSON-LD`). Later flows build on earlier ones.
- **Capability negotiation**: the agreed set is what Muse Atlas supports intersected with what the
  counterpart advertises. Negotiation fails if a capability required by the current intent is
  missing.
- **Message routing**: `AgentIntent(channel, action, params)` goes through the `MessageRouter` to a
  `ChannelHandler`.

### Configuration

`src/main/resources/application.yml`

| Property | Default | Meaning |
|----------|---------|---------|
| `poppy.demo.auto-run` | `true` | Run all scenarios once the server is ready |
| `poppy.demo.exit-after-run` | `false` | Exit after the run (exit code 1 if any scenario fails) |
| `poppy.demo.user-goal` | Lisbon trip | Goal given to Muse Atlas |
| `poppy.auth.issuer` | `https://idp.poppy.local` | Logical issuer (`iss`) |
| `poppy.auth.access-token-ttl` / `exchanged-token-ttl` | `10m` / `5m` | Token lifetimes |
| `poppy.auth.clients.*` | 3 clients | Grant types, scopes and permitted audiences per client |
| `logging.file.name` | `logs/poppy-trace.jsonl` | JSON trace log |
| profile `json-console` | off | Also print JSON on the console |

### Simulation boundaries

These parts are deliberately simplified for a self-contained, repeatable demo:

- **Identity provider.** The RSA key is generated in memory at startup. Client secrets are in plain
  text in `application.yml`. The consent screen approves automatically. There are no refresh tokens
  and no revocation.
- **Reasoning engine.** `ReasoningEngine` is a deterministic template, not an LLM. Sampling requests
  are approved automatically under a logged "demo policy".
- **Data.** Museums, restaurants, events and people are fictional, and the website uses the reserved
  `.example` domain.
- **Transport.** Everything runs in one JVM over `localhost` HTTP without TLS. In production each
  system is a separate deployment behind TLS, and the A2A channel encryption adds protection on top
  of TLS, not instead of it.
- **`/api/**`** is open with no authentication because it is a local demo control surface.
- **State** for sessions, channels, MCP sessions and traces lives in memory, and the trace store is
  capped at 200 traces.

### Extending

- **Use a real LLM.** Replace the body of `ReasoningEngine.complete(...)` and `understand(...)`. No
  protocol code changes.
- **Add a scenario.** Add a `ChannelHandler` for the channel, add the intent in
  `MuseAtlasAgent.plan`, and add a `DemoScenario` subclass with `order()` and `expectedContext()`.
- **Add an MCP tool.** Add a descriptor and a `switch` case in `McpToolCatalog`. Add a scope mapping
  in `AtlasKnowledgeMcpServer.METHOD_SCOPES` if it is a new method.
- **Send traces elsewhere.** The JSON file uses the Logstash layout, so it works with Filebeat or
  Fluent Bit → Elasticsearch, Loki and similar tools. Swapping `StructuredLogEncoder`'s
  `<format>logstash</format>` for `ecs` gives Elastic Common Schema.
