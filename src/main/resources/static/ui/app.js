/* Muse Atlas Simulator: runs the POPPY demo on the server and replays the recorded trace step by step.
 * Four tabs: the full journey, or one flow on its own (MCP, web browsing, agent-to-agent).
 * Data comes only from this app's own API: /api/demo/run[/{flow}], /api/demo/report, /api/traces/{id},
 * /api/sessions/{id}. */
(() => {
  "use strict";

  // ------------------------------------------------------------------ static model

  const ALL_LANES = {
    "muse-atlas": { label: "Muse Atlas", short: "Muse", sub: "agent" },
    "poppy-idp": { label: "Identity provider", short: "IdP", sub: "OAuth" },
    "atlas-knowledge-mcp": { label: "Atlas Knowledge (MCP)", short: "MCP", sub: "server" },
    "lisbon-museums.example": { label: "Lisbon Museums site", short: "Website", sub: "museums" },
    "orion-concierge": { label: "Orion Concierge", short: "Orion", sub: "peer agent" },
    "orion-booking-backend": { label: "Orion's backend", short: "Orion DB", sub: "bookings" },
  };
  const ALIASES = { "demo-runner": "muse-atlas", "agent://orion-concierge": "orion-concierge" };

  // Which system a log line describes, when it is not simply the caller (receiving-side classes).
  const OWNER_RULES = [
    [/\.mcp\.server\./, "atlas-knowledge-mcp"],
    [/\.web\.site\./, "lisbon-museums.example"],
    [/\.a2a\.peer\./, "orion-concierge"],
    [/\.security\.(IdentityProviderController|PoppyTokenService)$/, "poppy-idp"],
    [/\.mcp\.client\.McpSamplingCallbackController$/, "muse-atlas"],
  ];

  /*
   * Logical steps. Each stage (one recorded trace) is split into a few steps, each owning the phases that start it.
   * Events of other phases (token checks, state changes, capability negotiation) join the step they happen in.
   * Steps only move forward, so a step is always one contiguous run of events.
   */
  const STAGES = {
    BOOT: {
      title: "Sign in & plan", desc: "OIDC login with PKCE, goal → intents", domain: "auth",
      groups: [
        { id: "signin", title: "Sign in", desc: "OIDC login with PKCE, delegation grant", domain: "auth",
          phases: ["AUTH_AUTHORIZE", "AUTH_TOKEN_ISSUE", "AUTH_TOKEN_VERIFY"] },
        { id: "plan", title: "Plan the trip", desc: "Goal → one intent per channel", domain: "core", phases: ["AGENT_PLAN"] },
      ],
    },
    MCP: {
      title: "Agent → MCP", desc: "Weather, events and an itinerary", domain: "mcp",
      groups: [
        { id: "token", title: "Get an MCP token", desc: "Token exchange, MCP scopes only", domain: "auth", phases: ["AUTH_TOKEN_EXCHANGE"] },
        { id: "open", title: "Open the session", desc: "initialize, agree capabilities", domain: "mcp", phases: ["MCP_INITIALIZE"] },
        { id: "discover", title: "Discover", desc: "Tools, user data, prompt template", domain: "mcp",
          phases: ["MCP_TOOL_DISCOVERY", "MCP_RESOURCE_READ", "MCP_PROMPT_GET"] },
        { id: "tools", title: "Call tools", desc: "Weather, events, itinerary", domain: "mcp", phases: ["MCP_TOOL_EXEC"] },
        { id: "sampling", title: "Sampling", desc: "Server asks Muse Atlas's model", domain: "mcp", phases: ["MCP_SAMPLING"] },
        { id: "close", title: "Close", desc: "End the MCP session", domain: "mcp", phases: ["MCP_SHUTDOWN"] },
      ],
    },
    WEB: {
      title: "Agent → Website", desc: "Pick a museum, book a ticket", domain: "web",
      groups: [
        { id: "token", title: "Get a site token", desc: "Token exchange, web scopes only", domain: "auth", phases: ["AUTH_TOKEN_EXCHANGE"] },
        { id: "rules", title: "Read the rules", desc: "poppy-agent.json, robots.txt", domain: "web", phases: ["WEB_POLICY_CHECK"] },
        { id: "browse", title: "Browse & extract", desc: "Fetch pages, parse JSON-LD", domain: "web",
          phases: ["WEB_BROWSE_FETCH", "WEB_DOM_EXTRACT", "WEB_NAVIGATE"] },
        { id: "choose", title: "Choose a museum", desc: "Compare ratings", domain: "web", phases: ["WEB_METADATA_INGEST"] },
        { id: "book", title: "Book a ticket", desc: "Fill and submit the form", domain: "web", phases: ["WEB_INTERACT"] },
      ],
    },
    A2A: {
      title: "Agent → Agent", desc: "Delegate dinner to Orion", domain: "a2a",
      groups: [
        { id: "discover", title: "Discover Orion", desc: "Agent card, capabilities", domain: "a2a", phases: ["A2A_DISCOVERY"] },
        { id: "token", title: "Get an A2A token", desc: "Token exchange, act claim", domain: "auth", phases: ["AUTH_TOKEN_EXCHANGE"] },
        { id: "handshake", title: "Handshake", desc: "X25519 keys, shared secret", domain: "a2a", phases: ["A2A_HANDSHAKE"] },
        { id: "delegate", title: "Delegate", desc: "Encrypted task, minimal data", domain: "a2a", phases: ["A2A_TASK_DELEGATE"] },
        { id: "track", title: "Track & collect", desc: "Poll status, get result", domain: "a2a", phases: ["A2A_TASK_STATUS", "A2A_TASK_RESULT"] },
        { id: "close", title: "Close", desc: "Discard the channel key", domain: "a2a", phases: ["A2A_CLOSE"] },
      ],
    },
    DONE: {
      title: "Wrap up", desc: "Session completed, report written", domain: "core",
      groups: [{ id: "report", title: "Session closed", desc: "Session completed, report written", domain: "core", phases: [] }],
    },
  };
  // Phases that announce what comes next, so they join the following step rather than the one before.
  const FORWARD_PHASES = new Set(["INTENT_ROUTING", "SESSION_STATE", "DEMO"]);

  const FLOWS = {
    all: {
      tab: "Full journey",
      title: "Full journey: all three flows in one session",
      blurb: "Muse Atlas signs the user in, researches the trip over MCP, books a museum ticket on a website, then asks "
        + "another agent to book dinner. Each flow builds on what the earlier ones found: the website booking uses the "
        + "MCP preferences, and Orion books dinner on the museum day, near the museum.",
      runPath: "/api/demo/run",
      runLabel: "Run full journey",
      domain: "core",
      lanes: Object.keys(ALL_LANES),
      chips: ["auth", "mcp", "web", "a2a", "core"],
      results: ["MCP", "WEB", "A2A"],
      stages: ["BOOT", "MCP", "WEB", "A2A", "DONE"],
      stageCards: true, // the progress cards show whole flows; the timeline still groups by logical step
    },
    mcp: {
      tab: "MCP tools",
      title: "Agent → MCP server",
      blurb: "Muse Atlas connects to the Atlas Knowledge MCP server, discovers its tools, reads the user's preferences "
        + "and calls tools to research the trip. One tool needs written text, so the server asks Muse Atlas to write "
        + "it with Muse Atlas's own model (sampling).",
      runPath: "/api/demo/run/mcp",
      runLabel: "Run MCP flow",
      domain: "mcp",
      channel: "MCP",
      lanes: ["muse-atlas", "poppy-idp", "atlas-knowledge-mcp"],
      chips: ["auth", "mcp", "core"],
      results: ["MCP"],
      stages: ["BOOT", "MCP", "DONE"],
    },
    web: {
      tab: "Web browsing",
      title: "Agent → Website",
      blurb: "Muse Atlas browses a POPPY-aware museum website the way a well-behaved visitor would: it reads the "
        + "site's rules for agents, extracts structured data from each allowed page, picks the best-rated museum and "
        + "books a ticket through the site's form.",
      standalone: "Run on its own, there are no MCP preferences, so the ticket uses the default 10:00 slot.",
      runPath: "/api/demo/run/web",
      runLabel: "Run web browsing",
      domain: "web",
      channel: "WEB",
      lanes: ["muse-atlas", "poppy-idp", "lisbon-museums.example"],
      chips: ["auth", "web", "core"],
      results: ["WEB"],
      stages: ["BOOT", "WEB", "DONE"],
    },
    a2a: {
      tab: "Agent → Agent",
      title: "Agent → Agent (A2A)",
      blurb: "Muse Atlas finds Orion Concierge, checks it can book restaurants, sets up a private encrypted channel "
        + "and delegates the dinner booking with only the details needed. It then checks on the task until Orion "
        + "reports the result, and closes the channel.",
      standalone: "Run on its own, there is no museum ticket, so dinner is booked on the planned date in Baixa.",
      runPath: "/api/demo/run/a2a",
      runLabel: "Run agent → agent",
      domain: "a2a",
      channel: "A2A",
      lanes: ["muse-atlas", "poppy-idp", "orion-concierge", "orion-booking-backend"],
      chips: ["auth", "a2a", "core"],
      results: ["A2A"],
      stages: ["BOOT", "A2A", "DONE"],
    },
  };
  const FLOW_KEYS = ["all", "mcp", "web", "a2a"];
  const CHIP_LABELS = { auth: "Auth", mcp: "MCP", web: "Website", a2a: "Agent → Agent", core: "Agent core" };

  const SESSION_STATES = ["CREATED", "AUTHENTICATING", "AUTHENTICATED", "PLANNING", "EXECUTING",
    "DELEGATING", "AWAITING_PEER", "COMPLETED"];

  const PHASE_INFO = {
    AUTH_AUTHORIZE: "The user signs in and consents. Muse Atlas uses the authorization-code flow with PKCE, so an intercepted code is useless without the secret verifier.",
    AUTH_TOKEN_ISSUE: "The identity provider issues a token: the user's delegation grant for Muse Atlas, or a service token for a system that needs to call back.",
    AUTH_TOKEN_EXCHANGE: "Muse Atlas trades the user's delegation grant for a short-lived token that only works on one system, with only the scopes that system needs (RFC 8693).",
    AUTH_TOKEN_VERIFY: "The receiving system checks the bearer token: signature, issuer, expiry and audience. sub is the user, act is the agent acting for them.",
    SESSION_STATE: "Muse Atlas's session moves through its state machine. Illegal jumps are rejected.",
    AGENT_PLAN: "The reasoning engine turns the goal into three intents: one for the MCP server, one for the website, one for a peer agent.",
    INTENT_ROUTING: "The message router hands an intent to the channel handler for MCP, the web or A2A.",
    CAPABILITY_NEGOTIATION: "Both sides compare what they support. Only shared features are used, and the run stops if a required one is missing.",
    MCP_INITIALIZE: "Opens an MCP session. The server returns an Mcp-Session-Id that every later call carries.",
    MCP_TOOL_DISCOVERY: "Asks the MCP server which tools it offers and what inputs each one takes.",
    MCP_RESOURCE_READ: "Reads data from the MCP server, scoped to the user named in the token rather than the agent.",
    MCP_PROMPT_GET: "Fetches a reusable prompt template from the server, filled in with the trip details.",
    MCP_TOOL_EXEC: "Calls a tool on the MCP server. Each call needs the mcp:tools.execute scope.",
    MCP_SAMPLING: "The MCP server asks Muse Atlas to write text with Muse Atlas's own model (sampling). The server signs in as itself for this callback.",
    MCP_SHUTDOWN: "Closes the MCP session.",
    WEB_POLICY_CHECK: "Reads the site's rules for agents (poppy-agent.json and robots.txt) and skips pages that are disallowed or off-site.",
    WEB_BROWSE_FETCH: "Fetches a page, spaced by the site's crawl delay. Each request states its purpose in a Poppy-Intent header.",
    WEB_DOM_EXTRACT: "Parses the page: headings, links, JSON-LD structured data, and forms with agent hints.",
    WEB_NAVIGATE: "Opens the next museum page the policy allows.",
    WEB_METADATA_INGEST: "Compares the museums using their structured data and remembers the best-rated one.",
    WEB_INTERACT: "Fills the booking form from semantic hints, records exactly which personal data was shared, and submits it with a single-use form token.",
    A2A_DISCOVERY: "Finds the peer agent through its published agent card: identity, skills and auth requirements.",
    A2A_HANDSHAKE: "HELLO / WELCOME: both agents exchange ephemeral X25519 keys and derive the same channel key without ever sending it. Matching fingerprints prove it.",
    A2A_SECURE_MESSAGE: "An encrypted, numbered envelope (AES-256-GCM) on the private channel. Changed or replayed messages are rejected.",
    A2A_TASK_DELEGATE: "Hands the dinner booking to Orion with only the fields it needs (data minimisation).",
    A2A_TASK_STATUS: "Checks on the delegated task over the encrypted channel, or the peer reports its own progress.",
    A2A_TASK_RESULT: "Collects the finished task's result.",
    A2A_CLOSE: "Closes the channel and discards the key material.",
    DEMO: "Narration from the demo runner.",
  };

  const PRESETS = [
    "Plan a 3-day cultural trip to Lisbon in March and book dinner after a museum visit",
    "Plan a 2-day cultural trip to Lisbon in April and book dinner after a museum visit",
    "Plan a 5-day cultural trip to Lisbon in October and book dinner after a museum visit",
  ];

  // ------------------------------------------------------------------ state

  const emptyView = () => ({
    report: null, session: null, events: [], stageRanges: {}, cursor: 0, selected: null, t0: 0,
    seenWallet: new Set(), seenMemory: new Set(),
    exchanges: new Map(), exchangeList: [], // recorded HTTP exchanges for this run, by id and by start time
    stages: [], groups: [], // the run split into stages and logical steps (see STAGES)
    focus: null,            // { type: "group" | "stage", index }: the one step being studied, or null for the whole run
    open: new Map(),        // logical step key → expanded, for steps the user opened or closed by hand
    focusOpen: new Map(),   // the same while a focus is on; focused steps start open and this resets with the focus
  });
  const views = Object.fromEntries(FLOW_KEYS.map((k) => [k, emptyView()]));
  const ui = {
    tab: "all",
    timer: null,
    domains: new Set(["auth", "mcp", "web", "a2a", "core"]),
    narration: false,
    running: false,
    httpTab: "request", // which part of the HTTP call the inspector shows: request | response | cookies
    autoCollapse: true, // only the step being played is open, unless the user opened others
    pauseEach: false,   // playback stops at the end of every logical step
    pendingFocus: null, // a step key from the URL, applied once its run has loaded
  };
  const flow = () => FLOWS[ui.tab];
  const view = () => views[ui.tab];

  // ------------------------------------------------------------------ helpers

  const $ = (sel) => document.querySelector(sel);
  function el(tag, cls, text) {
    const e = document.createElement(tag);
    if (cls) e.className = cls;
    if (text !== undefined && text !== null) e.textContent = text;
    return e;
  }
  const canonical = (name) => ALIASES[name] || name;
  function laneIdx(name) {
    const i = flow().lanes.indexOf(canonical(name));
    return i < 0 ? 0 : i;
  }
  const laneName = (i) => ALL_LANES[flow().lanes[i]].label;
  const truncate = (s, n) => (s.length > n ? s.slice(0, n - 1) + "…" : s);
  const shortClass = (logger) => (logger || "").split(".").pop();

  function domainOf(phase) {
    if (!phase) return "core";
    if (phase.startsWith("AUTH_")) return "auth";
    if (phase.startsWith("MCP_")) return "mcp";
    if (phase.startsWith("WEB_")) return "web";
    if (phase.startsWith("A2A_")) return "a2a";
    return "core";
  }

  function ownerSystem(ev) {
    if (/LoggingJwtAuthenticationConverter$/.test(ev.logger || "")) return canonical(ev.targetSystem);
    for (const [re, lane] of OWNER_RULES) if (re.test(ev.logger || "")) return lane;
    return canonical(ev.sourceAgent);
  }

  function enrich(ev, i) {
    const msg = ev.message || "";
    const m = /^\[([A-Z0-9-]+)\]\s?/.exec(msg);
    let text = m ? msg.slice(m[0].length) : msg;
    const lead = text.trim().charAt(0);
    let kind = "note";
    if (lead === "→" || lead === "⇒") kind = "req";
    else if (lead === "←") kind = "res";
    else if (lead === "⇐") kind = "recv";
    if (lead && "→←⇐⇒".includes(lead)) text = text.trim().slice(1);
    const trimmed = text.trim();
    const isDemo = ev.phase === "DEMO";
    const isBanner = isDemo && /^▶\s*(SCENARIO|BOOTSTRAP)/.test(trimmed);
    return Object.assign({}, ev, {
      idx: i,
      tag: m ? m[1] : (ev.phase || "LOG"),
      text: trimmed,
      kind,
      domain: domainOf(ev.phase),
      failed: ev.level === "WARN" || ev.level === "ERROR" || trimmed.includes("✘"),
      owner: ownerSystem(ev),
      ts: Date.parse(ev.timestamp),
      banner: isBanner,
      noise: isDemo && (trimmed === "" || /^[╔║╚═─]/.test(trimmed)),
      narration: isDemo && !isBanner,
    });
  }

  function visible(e) {
    if (e.noise || e.banner) return false; // scenario banners are replaced by the stage headings
    if (e.narration) return ui.narration;
    return ui.domains.has(e.domain);
  }

  async function api(path, opts) {
    const res = await fetch(path, opts);
    if (res.status === 204) return null;
    if (!res.ok) {
      let detail = "";
      try { detail = (await res.json()).error || ""; } catch (_) { /* not JSON */ }
      throw new Error(`${opts && opts.method ? opts.method : "GET"} ${path} failed (HTTP ${res.status})${detail ? ": " + detail : ""}`);
    }
    return res.json();
  }

  function notice(msg) {
    const n = $("#notice");
    n.hidden = !msg;
    n.textContent = msg || "";
  }

  function setServer(ok, text) {
    const s = $("#server");
    s.className = "status-pill " + (ok ? "ok" : "bad");
    s.textContent = text;
  }

  /** Which tab a report belongs to: one scenario → that flow's tab, otherwise the full journey. */
  function tabForReport(report) {
    if (report.scenarios.length !== 1) return "all";
    const ch = report.scenarios[0].channel;
    return FLOW_KEYS.find((k) => FLOWS[k].channel === ch) || "all";
  }

  // ------------------------------------------------------------------ loading a run

  async function loadReport(tab, report) {
    const traceIds = [report.bootstrapTraceId, ...report.scenarios.map((s) => s.traceId)];
    const [session, ...traces] = await Promise.all([
      api(`/api/sessions/${encodeURIComponent(report.sessionId)}`),
      ...traceIds.map((t) => api(`/api/traces/${encodeURIComponent(t)}`)),
    ]);
    // Wire-level copies of each HTTP call. Servers built before this feature return 404: show the run without them.
    const exchangeLists = await Promise.all(traceIds.map((t) =>
      api(`/api/traces/${encodeURIComponent(t)}/exchanges`).catch(() => [])));
    const exchangeList = exchangeLists.flat()
      .map((x) => Object.assign(x, { _ts: Date.parse(x.startedAt) }))
      .sort((a, b) => a._ts - b._ts);
    const exchanges = new Map(exchangeList.map((x) => [x.id, x]));
    const stageOfTrace = { [report.bootstrapTraceId]: "BOOT" };
    report.scenarios.forEach((s) => { stageOfTrace[s.traceId] = s.channel; });

    const raw = traces.flat().map((e) => Object.assign(e, { _ts: Date.parse(e.timestamp) }));
    raw.sort((a, b) => a._ts - b._ts); // Array.prototype.sort is stable: same-ms events keep log order
    const events = raw.map(enrich);

    // The bootstrap trace also carries the closing lines (session COMPLETED, the report): those belong to the
    // final stage. Split where the last scenario starts, not where it ends: its closing narration can share a
    // millisecond with the COMPLETED line and sort after it.
    const scenarioStart = {};
    events.forEach((e, i) => {
      if (stageOfTrace[e.traceId] !== "BOOT" && !(e.traceId in scenarioStart)) scenarioStart[e.traceId] = i;
    });
    const lastScenarioStart = Math.max(-1, ...Object.values(scenarioStart));
    const ranges = {};
    events.forEach((e, i) => {
      let stage = stageOfTrace[e.traceId] || "BOOT";
      if (stage === "BOOT" && lastScenarioStart >= 0 && i > lastScenarioStart) stage = "DONE";
      e.stage = stage;
      if (!ranges[stage]) ranges[stage] = { first: i, last: i };
      ranges[stage].last = i;
    });

    views[tab] = Object.assign(emptyView(), {
      report, session, events, stageRanges: ranges, t0: events.length ? events[0].ts : 0,
      exchanges, exchangeList, ...buildGroups(tab, events, ranges),
    });
  }

  /**
   * Splits each stage into its logical steps (STAGES[stage].groups) and sets e.group on every event.
   * - An event whose phase starts a step moves to that step; steps never move backwards, so a late event of an
   *   earlier phase (a tool call finishing after sampling) stays where it is.
   * - An event logged while one of the current step's calls is still in flight (the peer's own progress during a
   *   delegate call) does not move on, unless it starts a new request itself.
   * - Other events join the current step, or the next one for phases that announce what follows (FORWARD_PHASES).
   */
  function buildGroups(tab, events, ranges) {
    const stages = [], groups = [];
    FLOWS[tab].stages.forEach((sk, si) => {
      if (!ranges[sk]) return;
      const def = STAGES[sk];
      const st = { key: sk, no: si + 1, title: def.title, desc: def.desc, domain: def.domain,
        first: ranges[sk].first, last: ranges[sk].last, groups: [] };
      const base = groups.length;
      def.groups.forEach((gd, gi) => {
        st.groups.push(groups.length);
        groups.push({ key: `${sk}.${gd.id}`, stage: stages.length, label: `${st.no}.${gi + 1}`, title: gd.title,
          desc: gd.desc, domain: gd.domain, first: -1, last: -1, calls: new Set() });
      });
      stages.push(st);
      const anchor = (phase) => def.groups.findIndex((gd) => gd.phases.includes(phase));
      const put = (i, local) => {
        const g = groups[base + local];
        events[i].group = base + local;
        if (g.first < 0) g.first = i;
        g.last = i;
      };
      const callStep = new Map(); // exchange id → step it started in
      let cur = -1, pending = [];
      for (let i = st.first; i <= st.last; i++) {
        const e = events[i];
        if (e.stage !== sk) continue;
        let target = -1;
        const a = anchor(e.phase);
        if (a >= 0) {
          target = Math.max(a, cur);
          const inFlight = e.exchangeId && callStep.get(e.exchangeId) === cur;
          if (target > cur && cur >= 0 && inFlight && e.kind !== "req") target = cur;
        } else if (!pending.length && !FORWARD_PHASES.has(e.phase) && cur >= 0) {
          target = cur;
        }
        if (target < 0) { pending.push(i); continue; }
        pending.forEach((p) => put(p, target));
        pending = [];
        put(i, target);
        cur = target;
        if (e.exchangeId && !callStep.has(e.exchangeId)) callStep.set(e.exchangeId, cur);
      }
      pending.forEach((p) => put(p, Math.max(cur, 0)));
    });
    const counted = new Set();
    events.forEach((e) => {
      if (!e.exchangeId || e.group === undefined || counted.has(e.exchangeId)) return;
      counted.add(e.exchangeId);
      groups[e.group].calls.add(e.exchangeId);
    });
    return { stages, groups };
  }

  async function runSimulation() {
    if (ui.running) return;
    const tab = ui.tab;
    const f = FLOWS[tab];
    const btn = $("#run");
    const goal = $("#goal").value.trim();
    ui.running = true;
    pause();
    btn.disabled = true;
    btn.classList.add("busy");
    $("#run-label").textContent = "Running Muse Atlas…";
    notice("");
    try {
      const report = await api(f.runPath, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(goal ? { goal } : {}),
      });
      setServer(true, "Server connected");
      const was = focusKey(views[tab]);
      await loadReport(tab, report);
      if (was) applyFocusKey(views[tab], was, false);
      renderTabs();
      if (ui.tab === tab) { reportNotice(); renderAll(); play(); }
    } catch (err) {
      notice(err.message + ". Is the Poppy server running (./mvnw spring-boot:run)?");
      setServer(false, "Server unreachable");
    } finally {
      ui.running = false;
      btn.disabled = false;
      btn.classList.remove("busy");
      $("#run-label").textContent = flow().runLabel;
    }
  }

  function reportNotice() {
    const r = view().report;
    if (!r || r.success) { notice(""); return; }
    const failed = r.scenarios.find((s) => !s.success);
    notice(failed ? `"${failed.name}" failed: ${failed.error || "see the timeline"}`
                  : "The run did not complete. Step through the timeline to see where it stopped.");
  }

  // ------------------------------------------------------------------ tabs

  function switchTab(tab, focus) {
    if (!FLOWS[tab]) tab = "all";
    pause();
    ui.tab = tab;
    updateHash();
    const f = flow();
    ui.domains = new Set(f.chips);
    document.title = tab === "all" ? "Muse Atlas Simulator" : `${f.tab} · Muse Atlas Simulator`;
    $("#flow-title").textContent = f.title;
    $("#flow-blurb").textContent = f.blurb + (f.standalone ? " " + f.standalone : "");
    $("#run-label").textContent = f.runLabel;
    $(".timeline").style.setProperty("--lanes", f.lanes.length);
    renderTabs(focus);
    renderChips();
    renderLanesHead();
    reportNotice();
    renderAll();
  }

  function renderTabs(focus) {
    const nav = $("#tabs");
    nav.replaceChildren();
    FLOW_KEYS.forEach((k) => {
      const f = FLOWS[k];
      const r = views[k].report;
      const b = el("button", `tab d-${f.domain}`);
      b.type = "button";
      b.id = `tab-${k}`;
      b.setAttribute("role", "tab");
      b.setAttribute("aria-selected", String(k === ui.tab));
      b.setAttribute("aria-controls", "panel");
      b.tabIndex = k === ui.tab ? 0 : -1;
      b.append(el("span", "swatch"), el("span", null, f.tab));
      if (r) b.append(el("span", `last ${r.success ? "ok" : "bad"}`, r.success ? "✓ ran" : "✗ failed"));
      b.addEventListener("click", () => switchTab(k));
      b.addEventListener("keydown", (ev) => {
        const i = FLOW_KEYS.indexOf(k);
        if (ev.key === "ArrowRight" || ev.key === "ArrowLeft") {
          ev.preventDefault();
          const next = FLOW_KEYS[(i + (ev.key === "ArrowRight" ? 1 : FLOW_KEYS.length - 1)) % FLOW_KEYS.length];
          switchTab(next, true);
        }
      });
      nav.append(b);
    });
    $("#panel").setAttribute("aria-labelledby", `tab-${ui.tab}`);
    const active = $(`#tab-${ui.tab}`);
    active.scrollIntoView({ block: "nearest", inline: "nearest" });
    if (focus) active.focus();
  }

  function renderChips() {
    const box = $("#chips");
    box.replaceChildren();
    flow().chips.forEach((d) => {
      const chip = el("button", `chip d-${d}`, CHIP_LABELS[d]);
      chip.type = "button";
      chip.setAttribute("aria-pressed", String(ui.domains.has(d)));
      chip.addEventListener("click", () => {
        const on = !ui.domains.has(d);
        chip.setAttribute("aria-pressed", String(on));
        if (on) ui.domains.add(d); else ui.domains.delete(d);
        renderRows();
        renderPanels();
      });
      box.append(chip);
    });
  }

  // ------------------------------------------------------------------ playback

  /** Playback range: the focused step or stage, or the whole run. Events before lo stay revealed but hidden. */
  function bounds() {
    const v = view();
    const r = focusRange(v);
    return r ? { lo: r.first, hi: r.last + 1 } : { lo: 0, hi: v.events.length };
  }

  function stepForward() {
    const v = view();
    const { hi } = bounds();
    if (v.cursor >= hi) return false;
    const from = v.cursor;
    while (v.cursor < hi) {
      v.cursor++;
      if (visible(v.events[v.cursor - 1])) break;
    }
    appendRows(from, v.cursor);
    renderPanels();
    return v.cursor < hi;
  }

  function stepBack() {
    const v = view();
    const { lo } = bounds();
    pause();
    while (v.cursor > lo) {
      v.cursor--;
      if (v.cursor === lo || visible(v.events[v.cursor - 1])) break;
    }
    v.selected = null;
    renderAll();
  }

  /** True when the last revealed event ends its logical step (for "pause after each step"). */
  function atStepEnd() {
    const v = view();
    const e = v.cursor ? v.events[v.cursor - 1] : null;
    if (!e || e.group === undefined) return false;
    const g = v.groups[e.group];
    for (let i = v.cursor; i <= g.last; i++) if (visible(v.events[i])) return false;
    return true;
  }

  function play() {
    const v = view();
    if (!v.events.length) return;
    const { lo, hi } = bounds();
    if (v.cursor >= hi || v.cursor < lo) { v.cursor = lo; v.selected = null; renderAll(); }
    const btn = $("#play");
    btn.classList.add("playing");
    btn.setAttribute("aria-label", "Pause");
    btn.querySelector(".play-label").textContent = "Pause";
    const tick = () => {
      if (!stepForward()) { pause(); return; }
      if (ui.pauseEach && atStepEnd()) { pause(); return; }
      ui.timer = setTimeout(tick, Number($("#speed").value));
    };
    clearTimeout(ui.timer);
    ui.timer = -1; // mark as playing before the first tick
    tick();
  }

  function pause() {
    clearTimeout(ui.timer);
    ui.timer = null;
    const v = view();
    const btn = $("#play");
    btn.classList.remove("playing");
    btn.setAttribute("aria-label", "Play");
    const { hi } = bounds();
    btn.querySelector(".play-label").textContent = v.events.length && v.cursor >= hi ? "Replay" : "Play";
  }

  const isPlaying = () => ui.timer !== null;

  function jumpTo(cursor) {
    const v = view();
    pause();
    const { lo, hi } = bounds();
    v.cursor = Math.max(lo, Math.min(cursor, hi));
    v.selected = null;
    reopenCurrent();
    renderAll();
  }

  /**
   * Previous / next logical step. While focused, moves the focus to the neighbouring step (or stage).
   * Otherwise reveals the whole next step (finishing the current one first), or goes back to the end of the
   * step before the current one.
   */
  function stepNav(dir) {
    const v = view();
    if (!v.events.length) return;
    pause();
    if (v.focus) {
      const list = v.focus.type === "stage" ? v.stages : v.groups;
      for (let i = v.focus.index + dir; i >= 0 && i < list.length; i += dir) {
        if (list[i].first >= 0 && (v.focus.type === "stage" || groupShown(i))) { setFocus({ type: v.focus.type, index: i }); return; }
      }
      return;
    }
    const order = v.groups.map((g, i) => i).filter((i) => v.groups[i].first >= 0 && groupShown(i));
    const cg = currentGroup();
    if (dir > 0) {
      let target = cg !== undefined && v.cursor <= v.groups[cg].last ? cg : order.find((i) => v.groups[i].first >= v.cursor);
      if (target === undefined) target = order[order.length - 1];
      if (target !== undefined) jumpTo(v.groups[target].last + 1);
    } else {
      const k = cg === undefined ? -1 : order.indexOf(cg);
      jumpTo(k > 0 ? v.groups[order[k - 1]].last + 1 : 0);
    }
    scrollToCurrent(true);
  }

  // ------------------------------------------------------------------ focus (pin one logical step)

  const focusTarget = (v) => (v.focus ? (v.focus.type === "stage" ? v.stages : v.groups)[v.focus.index] : null);
  function focusRange(v) {
    const t = focusTarget(v);
    return t && t.first >= 0 ? { first: t.first, last: t.last } : null;
  }
  const focusKey = (v) => { const t = focusTarget(v); return t ? t.key : null; };
  const inFocusGroup = (v, gi) => !v.focus
    || (v.focus.type === "group" ? v.focus.index === gi : v.groups[gi].stage === v.focus.index);

  /** Focus a step (or toggle it off if it is already focused) and show it complete, ready to replay. */
  function setFocus(f) {
    const v = view();
    pause();
    if (f && v.focus && v.focus.type === f.type && v.focus.index === f.index) f = null;
    const target = f && (f.type === "stage" ? v.stages : v.groups)[f.index];
    v.focus = target && target.first >= 0 ? f : null;
    v.selected = null;
    v.focusOpen.clear();
    if (v.focus) v.cursor = target.last + 1;
    updateHash();
    renderAll();
    const rows = $("#rows");
    rows.style.scrollBehavior = "auto";
    if (v.focus) rows.scrollTop = 0; else scrollToCurrent(true);
    rows.style.scrollBehavior = "";
  }

  /** Focus by key ("MCP" or "MCP.sampling"); without `render` it only sets the state of a view not on screen. */
  function applyFocusKey(v, key, render) {
    const gi = v.groups.findIndex((g) => g.key === key);
    const si = v.stages.findIndex((st) => st.key === key);
    const f = gi >= 0 ? { type: "group", index: gi } : si >= 0 ? { type: "stage", index: si } : null;
    if (!f) return false;
    if (render) { v.focus = null; setFocus(f); return true; }
    v.focus = f;
    v.focusOpen.clear();
    return true;
  }

  function updateHash() {
    const key = focusKey(view());
    const hash = `#${ui.tab}${key ? "/" + key : ""}`;
    if (location.hash !== hash) history.replaceState(null, "", hash);
  }

  // ------------------------------------------------------------------ timeline rendering

  function renderLanesHead() {
    const head = $("#lanes-head");
    head.replaceChildren(el("span", null, "Time"), el("span", null, "Step"));
    const lanes = el("div", "lanes");
    flow().lanes.forEach((id) => {
      const l = ALL_LANES[id];
      const c = el("div", "lane-label");
      c.append(el("b", null, l.short), el("span", null, l.sub));
      c.title = `${l.label} (${id})`;
      lanes.append(c);
    });
    head.append(lanes);
  }

  function geometry(e) {
    const s = laneIdx(e.sourceAgent), t = laneIdx(e.targetSystem);
    if (e.kind === "req" && s !== t) return { from: s, to: t };
    if (e.kind === "res" && s !== t) return { from: t, to: s, res: true };
    return { at: laneIdx(e.owner) };
  }

  function makeRow(e, animate) {
    if (e.banner) {
      const row = el("div", "row banner");
      row.append(el("span", null, e.text.replace(/^▶\s*/, "").replace(/\s*·\s*traceId=\w+/, "")));
      return row;
    }
    const n = flow().lanes.length;
    const row = el("button", `row d-${e.domain}${e.failed ? " failed" : ""}${e.narration ? " narration" : ""}${animate ? " enter" : ""}`);
    row.type = "button";
    row.dataset.idx = e.idx;
    const g = geometry(e);
    const route = g.at !== undefined ? `inside ${laneName(g.at)}` : `${laneName(g.from)} → ${laneName(g.to)}`;
    row.setAttribute("aria-label", `${e.tag}: ${e.text} (${route})`);

    const msg = el("span", "msg");
    msg.append(el("span", "tag", e.tag), el("span", "text", e.text), el("span", "route", route));
    const track = el("span", "track");
    if (g.at !== undefined) {
      const node = el("span", "node");
      node.style.left = `${((g.at + 0.5) / n) * 100}%`;
      track.append(node);
    } else {
      const lo = Math.min(g.from, g.to), hi = Math.max(g.from, g.to);
      const arrow = el("span", `arrow ${g.to > g.from ? "ltr" : "rtl"}${g.res ? " res" : ""}`);
      arrow.style.left = `${((lo + 0.5) / n) * 100}%`;
      arrow.style.width = `${((hi - lo) / n) * 100}%`;
      track.append(arrow);
    }
    row.append(el("span", "t", `+${e.ts - view().t0}ms`), msg, track);
    if (view().selected === e.idx) row.classList.add("selected");
    return row;
  }

  // ------------------------------------------------------------------ logical steps in the timeline

  const ICON_CHEV = '<svg class="chev" viewBox="0 0 24 24" aria-hidden="true"><path d="M9 6l6 6-6 6-1.4-1.4L12.2 12 7.6 7.4z"/></svg>';
  const ICON_PIN = '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M12 2a7 7 0 0 0-7 7c0 5 7 13 7 13s7-8 7-13a7 7 0 0 0-7-7zm0 9.5A2.5 2.5 0 1 1 12 6.5a2.5 2.5 0 0 1 0 5z"/></svg>';
  const STATUS_LABEL = { waiting: "Waiting", running: "Running", passed: "Done", failed: "Failed", skipped: "Not reached" };

  /** The logical step of the last revealed event: the one being played. */
  function currentGroup() {
    const v = view();
    for (let i = v.cursor - 1; i >= 0; i--) if (visible(v.events[i])) return v.events[i].group;
    return v.cursor ? v.events[v.cursor - 1].group : undefined;
  }

  function groupEvents(gi, upTo) {
    const v = view();
    const g = v.groups[gi];
    const out = [];
    if (g.first < 0) return out;
    for (let i = g.first; i <= Math.min(g.last, upTo); i++) {
      const e = v.events[i];
      if (e.group === gi && visible(e)) out.push(e);
    }
    return out;
  }
  /** A step is listed unless the filters hide every one of its events. */
  const groupShown = (gi) => view().groups[gi].first < 0 || groupEvents(gi, Infinity).length > 0;

  function isOpen(gi) {
    const v = view();
    const key = v.groups[gi].key;
    if (v.focus && inFocusGroup(v, gi)) return v.focusOpen.has(key) ? v.focusOpen.get(key) : true;
    if (v.open.has(key)) return v.open.get(key);
    return !ui.autoCollapse || gi === currentGroup();
  }
  const openState = (v) => (v.focus ? v.focusOpen : v.open);
  /** The step that playback or navigation just reached opens again, even if it was closed by hand earlier. */
  function reopenCurrent() {
    const v = view();
    const gi = currentGroup();
    if (gi !== undefined) openState(v).delete(v.groups[gi].key);
  }

  function statusOf(item, isStage) {
    const v = view();
    const done = v.events.length > 0 && v.cursor >= v.events.length;
    if (!item || item.first < 0) return done ? "skipped" : "waiting";
    if (v.cursor > item.last) {
      if (isStage && ["MCP", "WEB", "A2A"].includes(item.key)) {
        const sc = v.report.scenarios.find((x) => x.channel === item.key);
        return sc && !sc.success ? "failed" : "passed";
      }
      if (isStage && item.key === "DONE") return v.report.success ? "passed" : "failed";
      for (let i = item.first; i <= item.last; i++) if (v.events[i].level === "ERROR") return "failed";
      return "passed";
    }
    return v.cursor > item.first ? "running" : "waiting";
  }

  function statePill(status) {
    const pill = el("span", "state");
    pill.append(el("span", "dot"), document.createTextNode(STATUS_LABEL[status]));
    return pill;
  }

  function groupFacts(gi) {
    const v = view();
    const g = v.groups[gi];
    if (g.first < 0) return { text: "", rejected: 0 };
    const all = groupEvents(gi, Infinity);
    const shown = groupEvents(gi, v.cursor - 1).length;
    const ms = v.events[g.last].ts - v.events[g.first].ts;
    const rejected = all.filter((e) => e.failed).length;
    const count = shown > 0 && shown < all.length ? `${shown} / ${all.length}` : `${all.length}`;
    const calls = g.calls.size;
    return { text: `${count} event${all.length === 1 ? "" : "s"} · ${calls} call${calls === 1 ? "" : "s"} · ${ms} ms`, rejected };
  }

  function groupHead(gi) {
    const v = view();
    const g = v.groups[gi];
    const open = isOpen(gi);
    const status = statusOf(g, false);
    const head = el("div", "g-head");
    head.dataset.status = status;
    const toggle = el("button", "g-toggle");
    toggle.type = "button";
    toggle.dataset.action = "toggle";
    toggle.setAttribute("aria-expanded", String(open));
    toggle.setAttribute("aria-controls", `g-body-${gi}`);
    toggle.insertAdjacentHTML("beforeend", ICON_CHEV);
    toggle.append(el("span", "g-no", g.label), el("span", "g-title", g.title), el("span", "g-desc", g.desc));
    const facts = groupFacts(gi);
    const meta = el("span", "g-meta");
    meta.append(statePill(status));
    if (facts.rejected) meta.append(el("span", "g-rej", `${facts.rejected} rejected`));
    if (facts.text) meta.append(el("span", "g-facts", facts.text));
    const focused = v.focus && v.focus.type === "group" && v.focus.index === gi;
    const pin = el("button", "g-pin");
    pin.type = "button";
    pin.dataset.action = "focus";
    pin.disabled = g.first < 0;
    pin.setAttribute("aria-pressed", String(!!focused));
    pin.setAttribute("aria-label", focused ? `Stop focusing on ${g.title}` : `Focus on ${g.label} ${g.title}`);
    pin.title = focused ? "Show all steps" : "Focus on this step";
    pin.insertAdjacentHTML("beforeend", ICON_PIN);
    head.append(toggle, meta, pin);
    return head;
  }

  function stageHead(si) {
    const v = view();
    const st = v.stages[si];
    const status = statusOf(st, true);
    const head = el("div", `stage-head d-${st.domain}`);
    head.dataset.status = status;
    head.dataset.s = si;
    const sc = v.report && v.report.scenarios.find((x) => x.channel === st.key);
    head.append(el("span", "s-no", String(st.no)), el("span", "s-title", st.title), statePill(status),
      el("span", "s-meta", `${st.groups.length} step${st.groups.length === 1 ? "" : "s"}${sc ? ` · ${sc.durationMs} ms` : ""}`));
    const focused = v.focus && v.focus.type === "stage" && v.focus.index === si;
    const pin = el("button", "g-pin");
    pin.type = "button";
    pin.dataset.action = "focus-stage";
    pin.setAttribute("aria-pressed", String(!!focused));
    pin.setAttribute("aria-label", focused ? `Stop focusing on ${st.title}` : `Focus on ${st.title}`);
    pin.title = focused ? "Show all steps" : "Focus on this flow";
    pin.insertAdjacentHTML("beforeend", ICON_PIN);
    head.append(pin);
    return head;
  }

  function groupBody(gi, animateFrom) {
    const v = view();
    const body = el("div", "g-body");
    body.id = `g-body-${gi}`;
    const evs = groupEvents(gi, v.cursor - 1);
    if (!evs.length) {
      body.append(el("p", "g-empty", v.groups[gi].first < 0 ? "This step did not run." : "Not reached yet. Press Play, or the focus pin to see it complete."));
    }
    evs.forEach((e) => body.append(makeRow(e, e.idx >= animateFrom)));
    return body;
  }

  function groupBox(gi, animateFrom) {
    const v = view();
    const g = v.groups[gi];
    const box = el("section", `group d-${g.domain}${gi === currentGroup() ? " is-current" : ""}`);
    box.dataset.g = gi;
    box.setAttribute("aria-label", `Step ${g.label}: ${g.title}`);
    box.append(groupHead(gi));
    if (isOpen(gi)) box.append(groupBody(gi, animateFrom));
    return box;
  }

  function markCurrent() {
    const v = view();
    const rows = $("#rows");
    rows.querySelectorAll(".row.current").forEach((r) => r.classList.remove("current"));
    for (let i = v.cursor - 1; i >= bounds().lo && i >= 0; i--) {
      if (!visible(v.events[i])) continue;
      const row = rows.querySelector(`button.row[data-idx="${i}"]`);
      if (row) row.classList.add("current");
      break;
    }
  }

  /** Keeps the row being played (or its collapsed step) inside the scrolling timeline. */
  function scrollToCurrent(instant) {
    const rows = $("#rows");
    const target = rows.querySelector(".row.current") || rows.querySelector(".group.is-current");
    if (!target) return;
    const top = target.offsetTop, bottom = top + target.offsetHeight;
    if (instant) rows.style.scrollBehavior = "auto";
    if (top < rows.scrollTop + 8) rows.scrollTop = Math.max(0, top - 48);
    else if (bottom > rows.scrollTop + rows.clientHeight - 8) rows.scrollTop = bottom - rows.clientHeight + 24;
    if (instant) rows.style.scrollBehavior = "";
  }

  function setEmpty() {
    const v = view();
    const empty = $("#empty");
    empty.hidden = v.events.length > 0;
    empty.replaceChildren("No run yet for this tab. Press ", el("strong", null, flow().runLabel), ".");
  }

  function renderTools() {
    const v = view();
    const box = $("#tl-tools");
    box.replaceChildren();
    box.hidden = !v.events.length;
    if (!v.events.length) return;
    const info = el("div", "tl-info");
    const t = focusTarget(v);
    const btn = (label, action, title) => {
      const b = el("button", "btn small", label);
      b.type = "button";
      b.dataset.action = action;
      if (title) b.title = title;
      return b;
    };
    if (t) {
      const isStage = v.focus.type === "stage";
      const tag = el("span", `g-no d-${t.domain}`, isStage ? String(t.no) : t.label);
      info.classList.add("focused");
      info.append(el("span", "pin-mark", "Focused on"), tag, el("strong", null, t.title));
      box.append(info, btn("‹ Previous", "focus-prev", "Previous step (Shift+←)"),
        btn("Next ›", "focus-next", "Next step (Shift+→)"), btn("Show all steps", "unfocus"));
    } else {
      const shown = v.groups.filter((g, i) => groupShown(i)).length;
      info.append(el("strong", null, `${shown} steps`), document.createTextNode(` in ${v.stages.length} stages · click a step to open it, `),
        el("span", "pin-hint", "the pin to focus on it"));
      box.append(info);
    }
    const right = el("div", "tl-right");
    right.append(btn("Expand all", "expand-all"), btn("Collapse all", "collapse-all"));
    const auto = el("label", "toggle");
    const cb = el("input");
    cb.type = "checkbox";
    cb.checked = ui.autoCollapse;
    cb.dataset.action = "auto";
    auto.append(cb, document.createTextNode(" Open only the playing step"));
    const pe = el("label", "toggle");
    const cb2 = el("input");
    cb2.type = "checkbox";
    cb2.checked = ui.pauseEach;
    cb2.dataset.action = "pause-each";
    pe.append(cb2, document.createTextNode(" Pause after each step"));
    right.append(auto, pe);
    box.append(right);
  }

  /** Rebuilds the timeline: stage headings, then each logical step with its rows when open. */
  function renderRows(animateFrom = Infinity) {
    const v = view();
    const rows = $("#rows");
    const active = document.activeElement;
    const keep = active && rows.contains(active) && active.dataset.action
      ? { action: active.dataset.action, g: (active.closest(".group") || {}).dataset?.g, s: (active.closest(".stage-head") || {}).dataset?.s }
      : null;
    renderTools();
    rows.replaceChildren();
    const frag = document.createDocumentFragment();
    v.stages.forEach((st, si) => {
      if (v.focus && v.focus.type === "stage" && v.focus.index !== si) return;
      const members = st.groups.filter((gi) => inFocusGroup(v, gi) && groupShown(gi));
      if (!members.length) return;
      frag.append(stageHead(si));
      members.forEach((gi) => frag.append(groupBox(gi, animateFrom)));
    });
    rows.append(frag);
    markCurrent();
    setEmpty();
    if (keep) {
      const sel = keep.g !== undefined ? `.group[data-g="${keep.g}"] [data-action="${keep.action}"]`
        : keep.s !== undefined ? `.stage-head[data-s="${keep.s}"] [data-action="${keep.action}"]` : null;
      const again = sel && rows.querySelector(sel);
      if (again) again.focus({ preventScroll: true });
    }
  }

  /** Playback: add the new rows to the open step in place, or rebuild when the playing step changes. */
  function appendRows(from, to) {
    const v = view();
    const rows = $("#rows");
    const gi = v.events[to - 1].group;
    if (gi === undefined) { renderRows(from); return; }
    const prev = from > 0 ? v.events[from - 1].group : undefined;
    const box = rows.querySelector(`.group[data-g="${gi}"]`);
    const g = v.groups[gi];
    if (gi !== prev || !box || to - 1 >= g.last) {
      if (gi !== prev) reopenCurrent();
      renderRows(from);
      scrollToCurrent();
      return;
    }
    const oldHead = box.querySelector(".g-head");
    const hadFocus = oldHead.contains(document.activeElement) ? document.activeElement.dataset.action : null;
    const head = groupHead(gi);
    oldHead.replaceWith(head);
    if (hadFocus) head.querySelector(`[data-action="${hadFocus}"]`).focus({ preventScroll: true });
    const body = box.querySelector(".g-body");
    if (body) {
      const placeholder = body.querySelector(".g-empty");
      for (let i = from; i < to; i++) {
        const e = v.events[i];
        if (e.group === gi && visible(e)) { if (placeholder) placeholder.remove(); body.append(makeRow(e, true)); }
      }
    }
    markCurrent();
    scrollToCurrent();
  }

  function renderAll() {
    renderRows();
    renderPanels();
    pause();
    scrollToCurrent(true);
  }

  // ------------------------------------------------------------------ panels

  function currentEvent() {
    const v = view();
    if (v.selected !== null) return v.events[v.selected];
    for (let i = v.cursor - 1; i >= 0; i--) if (visible(v.events[i]) && !v.events[i].banner) return v.events[i];
    return null;
  }

  function renderPanels() {
    renderProgress();
    renderSteps();
    renderInspector();
    renderStates();
    renderWallet();
    renderMemory();
    renderResults();
  }

  function renderProgress() {
    const v = view();
    const { lo, hi } = bounds();
    let total = 0, shown = 0;
    for (let i = lo; i < hi; i++) {
      if (!visible(v.events[i])) continue;
      total++;
      if (i < v.cursor) shown++;
    }
    $("#counter").textContent = `${shown} / ${total}${v.focus ? " in step" : ""}`;
    $("#bar").style.width = hi > lo ? `${((v.cursor - lo) / (hi - lo)) * 100}%` : "0";
  }

  /** Progress cards: whole flows on the full journey, logical steps on a single-flow tab. Click to focus. */
  function renderSteps() {
    const v = view();
    const f = flow();
    const list = $("#stages");
    list.replaceChildren();
    const items = [];
    f.stages.forEach((sk, si) => {
      const def = STAGES[sk];
      if (f.stageCards) {
        const idx = v.stages.findIndex((st) => st.key === sk);
        items.push({ type: "stage", index: idx, label: String(si + 1), title: def.title, desc: def.desc, domain: def.domain });
      } else {
        def.groups.forEach((gd, gi) => {
          const idx = v.groups.findIndex((g) => g.key === `${sk}.${gd.id}`);
          items.push({ type: "group", index: idx, label: `${si + 1}.${gi + 1}`, title: gd.title, desc: gd.desc, domain: gd.domain });
        });
      }
    });
    list.classList.toggle("many", items.length > 6);
    items.forEach((it) => {
      const obj = it.index >= 0 ? (it.type === "stage" ? v.stages : v.groups)[it.index] : null;
      const status = statusOf(obj, it.type === "stage");
      const focused = !!(v.focus && obj && v.focus.type === it.type && v.focus.index === it.index);
      const li = el("li");
      const b = el("button", `stage d-${it.domain}${focused ? " focused" : ""}`);
      b.type = "button";
      b.dataset.status = status;
      b.setAttribute("aria-pressed", String(focused));
      const kicker = el("span", "kicker");
      kicker.append(el("span", null, `Step ${it.label}`), statePill(status));
      let meta = "—";
      if (obj && obj.first >= 0) {
        if (it.type === "stage") {
          const sc = v.report.scenarios.find((s) => s.channel === obj.key);
          meta = `${obj.groups.length} steps · ${obj.last - obj.first + 1} events${sc ? ` · ${sc.durationMs} ms` : ""}`;
        } else {
          meta = groupFacts(it.index).text;
        }
      }
      b.append(kicker, el("span", "title", it.title), el("span", "desc", it.desc), el("span", "meta", meta));
      b.disabled = !obj || obj.first < 0;
      b.title = b.disabled ? "" : focused ? "Show all steps again" : `Focus on "${it.title}": show only this step and replay it on its own`;
      b.addEventListener("click", () => setFocus({ type: it.type, index: it.index }));
      li.append(b);
      list.append(li);
    });
  }

  function renderInspector() {
    const v = view();
    const box = $("#inspector");
    box.replaceChildren();
    const e = currentEvent();
    if (!e) {
      box.append(el("h2", null, "Current step"),
        el("p", "placeholder", v.events.length
          ? "Press Play or the → key to replay this run one call at a time. Click any row to inspect it."
          : `No run yet. Press ${flow().runLabel}.`));
      return;
    }
    const head = el("div", "head");
    head.append(el("h2", null, v.selected !== null ? "Selected step" : "Current step"), el("span", `tag d-${e.domain}`, e.tag));
    head.append(e.failed ? el("span", "badge bad", "Rejected") : el("span", "badge ok", "OK"));
    if (e.group !== undefined) {
      const g = v.groups[e.group];
      head.append(el("span", `badge step d-${g.domain}`, `Step ${g.label} · ${g.title}`));
    }
    if (v.selected !== null) {
      const unpin = el("button", "badge plain", "Follow playback");
      unpin.type = "button";
      unpin.style.cursor = "pointer";
      unpin.style.border = "0";
      unpin.addEventListener("click", () => { v.selected = null; renderRows(); renderInspector(); });
      head.append(unpin);
    }
    const g = geometry(e);
    const title = g.at !== undefined ? `Inside ${laneName(g.at)}`
      : `${laneName(g.from)} → ${laneName(g.to)}${g.res ? " (response)" : ""}`;
    box.append(head, el("h3", null, title));
    box.append(el("p", "explain", PHASE_INFO[e.phase] || ""));
    box.append(el("pre", "raw", e.text));
    renderHttp(box, e);

    box.append(el("h4", "section", "Log attributes"));
    const dl = el("dl", "facts");
    const add = (k, val, hl) => { dl.append(el("dt", null, k), el("dd", hl ? "hl" : null, val)); };
    add("time", `+${e.ts - v.t0} ms`);
    add("phase", e.phase || "—");
    add("caller → target", `${e.sourceAgent || "—"} → ${e.targetSystem || "—"}`);
    add("logged by", `${shortClass(e.logger)} (${e.thread})`);
    Object.entries(e.attributes || {}).forEach(([k, val]) => {
      if (val === null || val === undefined || val === "") return;
      add(k, truncate(String(val), 400), k === "keyFingerprint" || k === "act" || k === "aud");
    });
    box.append(dl);
  }

  // ------------------------------------------------------------------ HTTP call (request, response, cookies)

  const JWT_RE = /eyJ[A-Za-z0-9_-]+\.eyJ[A-Za-z0-9_-]+\.(?:‹signature hidden›|[A-Za-z0-9_-]+)/g;

  function headerValue(headers, name) {
    const key = Object.keys(headers || {}).find((k) => k.toLowerCase() === name.toLowerCase());
    return key ? headers[key][0] : null;
  }

  function decodeJwt(token) {
    try {
      const part = (i) => {
        const s = token.split(".")[i].replace(/-/g, "+").replace(/_/g, "/");
        const bin = atob(s + "=".repeat((4 - (s.length % 4)) % 4));
        return JSON.parse(new TextDecoder().decode(Uint8Array.from(bin, (c) => c.charCodeAt(0))));
      };
      return { header: part(0), claims: part(1) };
    } catch (_) {
      return null;
    }
  }

  /**
   * The HTTP exchange a step belongs to.
   * - Logged during the call: linked by exchangeId.
   * - A protocol client's "→ …" line is written just before its HTTP call starts, and its "← …" line just after
   *   the call returns, so neither carries the id: take the next (or previous) call between the same two systems.
   * - Anything else made no call: show the most recent call before it, labelled as such.
   */
  function exchangeFor(e) {
    const v = view();
    if (e.exchangeId && v.exchanges.has(e.exchangeId)) return { x: v.exchanges.get(e.exchangeId), relation: "during" };
    const sameHop = (x) => canonical(x.caller) === canonical(e.sourceAgent) && canonical(x.target) === canonical(e.targetSystem);
    if (e.kind === "req") {
      const next = v.exchangeList.find((x) => x._ts >= e.ts && sameHop(x));
      if (next && next._ts - e.ts < 2000) return { x: next, relation: "sends" };
    }
    let prev = null, prevHop = null;
    for (const x of v.exchangeList) {
      if (x._ts > e.ts) break;
      prev = x;
      if (sameHop(x)) prevHop = x;
    }
    if (e.kind === "res" && prevHop) return { x: prevHop, relation: "receives" };
    return { x: prev, relation: "none" };
  }

  function kvTable(rows) {
    const table = el("table", "kv");
    const body = el("tbody");
    rows.forEach(([k, val]) => {
      const tr = el("tr");
      tr.append(el("th", null, k), el("td", null, val));
      body.append(tr);
    });
    table.append(body);
    return table;
  }

  function headersBlock(headers) {
    const rows = [];
    Object.entries(headers || {}).forEach(([name, values]) => values.forEach((val) => rows.push([name, val])));
    if (!rows.length) return el("p", "none", "No headers.");
    return kvTable(rows);
  }

  function tokensBlock(texts) {
    const found = new Set();
    texts.forEach((t) => (String(t || "").match(JWT_RE) || []).forEach((tok) => found.add(tok)));
    if (!found.size) return null;
    const wrap = el("div", "tokens");
    found.forEach((tok) => {
      const d = decodeJwt(tok);
      if (!d) return;
      const det = el("details", "claims");
      const sum = el("summary", null, `Decoded token · aud ${[].concat(d.claims.aud || "—").join(", ")}`);
      det.append(sum, el("pre", "body", JSON.stringify({ header: d.header, claims: d.claims }, null, 2)));
      wrap.append(det);
    });
    return wrap.childNodes.length ? wrap : null;
  }

  function bodyBlock(msg) {
    if (!msg || !msg.body) return el("p", "none", msg && msg.bodyBytes ? `${msg.bodyBytes} bytes (not text).` : "No body.");
    const type = (headerValue(msg.headers, "content-type") || "").toLowerCase();
    const frag = document.createDocumentFragment();
    let shown = false;
    if (type.includes("json") || /^[[{]/.test(msg.body.trim())) {
      try {
        frag.append(el("pre", "body", JSON.stringify(JSON.parse(msg.body), null, 2)));
        shown = true;
      } catch (_) { /* not valid JSON (for example truncated): show as text */ }
    }
    if (!shown && type.includes("x-www-form-urlencoded")) {
      frag.append(kvTable([...new URLSearchParams(msg.body).entries()]));
      shown = true;
    }
    if (!shown) frag.append(el("pre", "body", msg.body));
    const meta = `${type || "no content type"} · ${msg.bodyBytes} bytes${msg.bodyTruncated ? " · truncated for display" : ""}`;
    frag.append(el("p", "meta", meta));
    return frag;
  }

  function renderHttp(box, e) {
    const section = el("section", "http");
    section.append(el("h4", "section", "HTTP call"));
    const { x, relation } = exchangeFor(e);
    const v = view();
    if (!v.exchangeList.length) {
      section.append(el("p", "none", v.events.length
        ? "This server doesn't record HTTP messages yet. Restart it with the latest build to see requests and responses."
        : "No run yet."));
      box.append(section);
      return;
    }
    if (!x) {
      section.append(el("p", "none", "No HTTP call had been made yet at this point in the run."));
      box.append(section);
      return;
    }
    const where = ALL_LANES[e.owner] ? ALL_LANES[e.owner].label : e.owner;
    const context = {
      sends: "This step sends the request below.",
      receives: "This step reads the response below.",
      // Written by the caller during its own call: the interceptor's "→ POST …" / "← 200 …" lines.
      during: e.owner === canonical(x.caller) && e.kind === "req" ? "This step sends the request below."
        : e.owner === canonical(x.caller) && e.kind === "res" ? "This step receives the response below."
        : e.owner === canonical(x.caller) ? `Logged by ${where} while its call below was in progress.`
        : `Logged by ${where} while handling the call below.`,
      none: `This step made no HTTP call: it happened inside ${where}. Showing the most recent call before it.`,
    }[relation];
    section.append(el("p", `context${relation === "none" ? " muted" : ""}`, context));

    const path = x.url.replace(/^https?:\/\/[^/]+/, "");
    const summary = el("div", "call");
    const line = el("div", "call-line");
    line.append(el("span", "method", x.method), el("span", "path", path));
    const status = x.status == null ? "no response" : `${x.status}${x.statusText ? " " + x.statusText : ""}`;
    line.append(el("span", `status ${x.status == null || x.status >= 400 ? "bad" : "ok"}`, status));
    summary.append(line);
    const callerLabel = ALL_LANES[canonical(x.caller)] ? ALL_LANES[canonical(x.caller)].label : x.caller;
    const targetLabel = ALL_LANES[canonical(x.target)] ? ALL_LANES[canonical(x.target)].label : x.target;
    summary.append(el("div", "call-meta",
      `${callerLabel} → ${targetLabel} · ${x.durationMs} ms · ${x.id}${x.parentId ? ` · made while handling ${x.parentId}` : ""}`));
    if (x.error) summary.append(el("p", "error", x.error));
    section.append(summary);

    const cookies = x.cookies || [];
    const tabs = el("div", "subtabs");
    tabs.setAttribute("role", "tablist");
    const parts = [["request", "Request"], ["response", "Response"], ["cookies", `Cookies (${cookies.length})`]];
    parts.forEach(([key, label]) => {
      const b = el("button", "subtab", label);
      b.type = "button";
      b.setAttribute("role", "tab");
      b.setAttribute("aria-selected", String(ui.httpTab === key));
      b.addEventListener("click", () => { ui.httpTab = key; renderInspector(); });
      tabs.append(b);
    });
    section.append(tabs);

    const pane = el("div", "subpane");
    if (ui.httpTab === "request") {
      pane.append(el("p", "url", `${x.method} ${x.url}`));
      pane.append(el("h5", null, "Headers"), headersBlock(x.request.headers));
      pane.append(el("h5", null, "Body"), bodyBlock(x.request));
      const toks = tokensBlock([...Object.values(x.request.headers || {}).flat(), x.request.body]);
      if (toks) pane.append(el("h5", null, "Tokens in this request"), toks);
    } else if (ui.httpTab === "response") {
      if (!x.response) {
        pane.append(el("p", "none", x.error ? "No response: the call failed." : "No response recorded."));
      } else {
        pane.append(el("p", "url", `HTTP ${status}`));
        pane.append(el("h5", null, "Headers"), headersBlock(x.response.headers));
        pane.append(el("h5", null, "Body"), bodyBlock(x.response));
        const toks = tokensBlock([...Object.values(x.response.headers || {}).flat(), x.response.body]);
        if (toks) pane.append(el("h5", null, "Tokens in this response"), toks);
      }
    } else if (!cookies.length) {
      pane.append(el("p", "none", "No cookies were sent or set on this call. POPPY systems authenticate each "
        + "request with a bearer token or client credentials, not cookies."));
    } else {
      pane.append(kvTable(cookies.map((c) => [`${c.direction === "sent" ? "Sent" : "Set"} · ${c.name}`,
        c.value + (c.attributes ? `  (${c.attributes})` : "")])));
    }
    section.append(pane);
    section.append(el("p", "meta", "Token signatures and client secrets are hidden in these copies; claims stay readable."));
    box.append(section);
  }

  const revealedEvents = () => view().events.slice(0, view().cursor);

  function renderStates() {
    const seen = [];
    revealedEvents().forEach((e) => {
      if (e.phase === "SESSION_STATE" && e.attributes && e.attributes.to) seen.push(e.attributes.to);
    });
    const now = seen[seen.length - 1];
    const list = $("#states");
    list.replaceChildren();
    const names = SESSION_STATES.concat(seen.includes("FAILED") ? ["FAILED"] : []);
    names.forEach((s) => {
      const li = el("li", s === now ? (s === "FAILED" ? "now failed" : "now") : (seen.includes(s) ? "seen" : ""), s);
      if (s === now) li.setAttribute("aria-current", "step");
      list.append(li);
    });
  }

  function domainForAud(aud) {
    if (aud.startsWith("mcp://")) return "mcp";
    if (aud.startsWith("https://")) return "web";
    if (aud.startsWith("agent://")) return "a2a";
    return "auth";
  }

  function renderWallet() {
    const v = view();
    const items = new Map();
    revealedEvents().forEach((e) => {
      const a = e.attributes || {};
      if (!a.aud) return;
      if (e.phase === "AUTH_TOKEN_EXCHANGE") {
        items.set(`muse-atlas|${a.aud}`, { holder: "Muse Atlas", kind: "exchanged, acting for the user", aud: a.aud, scope: a.scope, domain: domainForAud(a.aud) });
      } else if (e.phase === "AUTH_TOKEN_ISSUE" && /delegation grant/i.test(e.text)) {
        items.set(`grant|${a.aud}`, { holder: "Muse Atlas", kind: "user's delegation grant (never sent on)", aud: a.aud, scope: a.scope, domain: "auth" });
      } else if (e.phase === "AUTH_TOKEN_ISSUE" && /service-identity/i.test(e.text)) {
        const holder = a.clientId || e.sourceAgent;
        items.set(`${holder}|${a.aud}`, { holder, kind: "service identity, for its callback", aud: a.aud, scope: a.scope, domain: "core" });
      }
    });
    const list = $("#wallet");
    list.replaceChildren();
    $("#wallet-count").textContent = items.size ? `(${items.size})` : "";
    if (!items.size) { const n = el("li", "none", "No tokens yet."); n.style.border = "0"; list.append(n); return; }
    items.forEach((t, key) => {
      const li = el("li", `d-${t.domain}${v.seenWallet.has(key) ? "" : " new"}`);
      v.seenWallet.add(key);
      li.append(el("div", "aud", t.aud), el("div", "who", `${t.holder} · ${t.kind}`));
      const scopes = el("div", "scopes");
      String(t.scope || "").split(/\s+/).filter(Boolean).forEach((s) => scopes.append(el("span", null, s)));
      li.append(scopes);
      list.append(li);
    });
  }

  function summarize(val) {
    if (val === null || val === undefined) return "—";
    if (typeof val === "string") return val;
    if (Array.isArray(val)) return `${val.length} item${val.length === 1 ? "" : "s"}: ` + val.map((x) => (typeof x === "object" ? (x.name || x.title || JSON.stringify(x)) : x)).join(", ");
    return Object.entries(val).map(([k, x]) => `${k}: ${typeof x === "object" ? JSON.stringify(x) : x}`).join(" · ");
  }

  function renderMemory() {
    const v = view();
    const list = $("#memory");
    list.replaceChildren();
    const ctx = (v.session && v.session.context) || {};
    const last = v.cursor ? v.events[v.cursor - 1].ts : -Infinity;
    const done = v.cursor >= v.events.length && v.events.length > 0;
    const facts = Object.entries(ctx)
      .map(([key, f]) => ({ key, f, at: Date.parse(f.at) }))
      .filter((x) => done || x.at <= last)
      .sort((a, b) => a.at - b.at);
    $("#memory-count").textContent = facts.length ? `(${facts.length})` : "";
    if (!facts.length) { const n = el("li", "none", "Nothing learned yet."); n.style.border = "0"; list.append(n); return; }
    facts.forEach(({ key, f }) => {
      const li = el("li", v.seenMemory.has(key) ? "" : "new");
      v.seenMemory.add(key);
      li.append(el("div", "key", key), el("div", "src", `from ${f.source}`), el("div", "val", truncate(summarize(f.value), 260)));
      list.append(li);
    });
  }

  function renderResults() {
    const v = view();
    const box = $("#results");
    box.replaceChildren();
    const keys = flow().results;
    box.classList.toggle("single", keys.length === 1);
    const byChannel = {};
    (v.report ? v.report.scenarios : []).forEach((s) => { byChannel[s.channel] = s; });
    const standalone = ui.tab !== "all";
    const card = (key, domain, kicker, fill) => {
      const s = byChannel[key];
      const r = v.stageRanges[key];
      const ready = s && r && v.cursor > r.last;
      const c = el("article", `card result d-${domain}${ready ? "" : " pending"}`);
      c.append(el("span", "kicker", kicker));
      if (!ready) { c.append(el("h3", null, v.report ? "Waiting for this step…" : "Not run yet")); return c; }
      if (!s.success) { c.append(el("h3", null, "Did not complete"), el("p", null, s.error || "")); return c; }
      fill(c, s.data || {});
      if (standalone && FLOWS[ui.tab].standalone) c.append(el("p", "note", FLOWS[ui.tab].standalone));
      return c;
    };
    const builders = {
      MCP: () => card("MCP", "mcp", "Research · MCP", (c, d) => {
        c.append(el("h3", null, "Trip itinerary"));
        if (d.weather) c.append(el("p", null, d.weather));
        const days = String(d.itinerary || "").split(/\s*Day \d+ — /).slice(1);
        if (days.length) {
          const ul = el("ul");
          days.forEach((t, i) => ul.append(el("li", null, `Day ${i + 1}: ${t.replace(/\.$/, "")}`)));
          c.append(ul);
        } else if (d.itinerary) c.append(el("p", null, d.itinerary));
        if (d.events !== undefined) c.append(el("p", null, `${d.events} cultural events found`));
      }),
      WEB: () => card("WEB", "web", "Ticket · Website", (c, d) => {
        c.append(el("h3", null, d.museum || "Museum booked"));
        if (d.rating) c.append(el("p", null, `★ ${d.rating}, the highest rated museum the site allowed`));
        c.append(el("p", "big", d.reservation || ""), el("p", null, d.startTime ? `Timed entry ${d.startTime.replace("T", " at ")}` : ""));
      }),
      A2A: () => card("A2A", "a2a", "Dinner · Agent → Agent", (c, d) => {
        c.append(el("h3", null, d.restaurant || "Dinner booked"));
        c.append(el("p", "big", d.confirmation || ""), el("p", null, d.time ? `Table on ${d.time}, booked by Orion Concierge` : ""));
      }),
    };
    keys.forEach((k) => box.append(builders[k]()));
  }

  // ------------------------------------------------------------------ wiring

  function wire() {
    const presets = $("#presets");
    PRESETS.forEach((p) => {
      const b = el("button", "preset", p.replace("Plan a ", "").replace(" and book dinner after a museum visit", ""));
      b.type = "button";
      b.title = p;
      b.addEventListener("click", () => { $("#goal").value = p; $("#goal").dataset.touched = "1"; });
      presets.append(b);
    });
    $("#goal").addEventListener("input", (ev) => { ev.target.dataset.touched = "1"; });
    $("#run").addEventListener("click", runSimulation);
    $("#play").addEventListener("click", () => (isPlaying() ? pause() : play()));
    $("#step").addEventListener("click", () => { pause(); stepForward(); pause(); });
    $("#back").addEventListener("click", stepBack);
    $("#prev-group").addEventListener("click", () => stepNav(-1));
    $("#next-group").addEventListener("click", () => stepNav(1));
    $("#restart").addEventListener("click", () => jumpTo(0));
    $("#end").addEventListener("click", () => jumpTo(view().events.length));
    $("#tl-tools").addEventListener("click", (ev) => {
      const b = ev.target.closest("button[data-action]");
      if (!b) return;
      const v = view();
      const act = b.dataset.action;
      if (act === "unfocus") setFocus(null);
      else if (act === "focus-prev") stepNav(-1);
      else if (act === "focus-next") stepNav(1);
      else if (act === "expand-all" || act === "collapse-all") {
        v.groups.forEach((g) => openState(v).set(g.key, act === "expand-all"));
        renderRows();
        scrollToCurrent(true);
      }
    });
    $("#tl-tools").addEventListener("change", (ev) => {
      const act = ev.target.dataset.action;
      if (act === "auto") {
        ui.autoCollapse = ev.target.checked;
        view().open.clear(); // back to the automatic behaviour for every step
        view().focusOpen.clear();
        renderRows();
        scrollToCurrent(true);
      } else if (act === "pause-each") ui.pauseEach = ev.target.checked;
    });
    $("#speed").addEventListener("change", () => { if (isPlaying()) play(); });
    $("#narration").addEventListener("change", (ev) => { ui.narration = ev.target.checked; renderRows(); renderPanels(); });
    $("#rows").addEventListener("click", (ev) => {
      const action = ev.target.closest("[data-action]");
      if (action) {
        const v = view();
        const gi = Number((action.closest(".group") || {}).dataset?.g);
        if (action.dataset.action === "toggle") {
          openState(v).set(v.groups[gi].key, !isOpen(gi));
          renderRows();
        } else if (action.dataset.action === "focus") {
          setFocus({ type: "group", index: gi });
        } else if (action.dataset.action === "focus-stage") {
          setFocus({ type: "stage", index: Number(action.closest(".stage-head").dataset.s) });
        }
        return;
      }
      const row = ev.target.closest("button.row");
      if (!row) return;
      const v = view();
      const idx = Number(row.dataset.idx);
      v.selected = v.selected === idx ? null : idx;
      $("#rows").querySelectorAll(".row.selected").forEach((r) => r.classList.remove("selected"));
      if (v.selected !== null) row.classList.add("selected");
      renderInspector();
    });
    document.addEventListener("keydown", (ev) => {
      const t = ev.target;
      if (t.closest && t.closest("textarea, input, select, [role=tab]")) return;
      if (ev.key === " " && !(t.closest && t.closest("button"))) { ev.preventDefault(); isPlaying() ? pause() : play(); }
      else if (ev.key === "Escape" && view().focus) { ev.preventDefault(); setFocus(null); }
      else if (ev.shiftKey && (ev.key === "ArrowRight" || ev.key === "ArrowLeft")) { ev.preventDefault(); stepNav(ev.key === "ArrowRight" ? 1 : -1); }
      else if (ev.key === "ArrowRight") { ev.preventDefault(); pause(); stepForward(); pause(); }
      else if (ev.key === "ArrowLeft") { ev.preventDefault(); stepBack(); }
    });
    window.addEventListener("hashchange", () => {
      const { tab, key } = parseHash();
      if (FLOWS[tab] && tab !== ui.tab) switchTab(tab);
      if (key && key !== focusKey(view())) applyFocusKey(view(), key, true);
      else if (!key && view().focus) setFocus(null);
    });
  }

  /** "#mcp" or "#mcp/MCP.sampling": a tab, optionally with a focused stage or logical step. */
  function parseHash() {
    const [tab, key] = decodeURIComponent(location.hash.slice(1)).split("/");
    return { tab: FLOWS[tab] ? tab : "all", key: key || null };
  }

  async function init() {
    wire();
    const start = parseHash();
    ui.pendingFocus = start.key;
    switchTab(start.tab);
    try {
      const report = await api("/api/demo/report");
      setServer(true, "Server connected");
      if (report) {
        const tab = tabForReport(report);
        await loadReport(tab, report);
        if (!$("#goal").dataset.touched && views[tab].session && views[tab].session.goal) {
          $("#goal").value = views[tab].session.goal;
        }
        if (ui.pendingFocus && tab === ui.tab && applyFocusKey(views[tab], ui.pendingFocus, false)) {
          views[tab].cursor = focusRange(views[tab]).last + 1;
        }
        ui.pendingFocus = null;
        switchTab(ui.tab);
      } else {
        $("#goal").value = PRESETS[0];
      }
    } catch (err) {
      setServer(false, "Server unreachable");
      $("#goal").value = PRESETS[0];
      notice("Can't reach the Poppy server. Start it with ./mvnw spring-boot:run, then reload this page.");
    }
  }

  init();
})();
