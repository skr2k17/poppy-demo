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

  const BOOT_STEP = { title: "Sign in & plan", desc: "OIDC login with PKCE, goal → intents", stage: "BOOT", domain: "auth" };
  const DONE_STEP = { title: "Session closed", desc: "Session completed, report written", stage: "DONE", domain: "core" };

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
      steps: [
        BOOT_STEP,
        { title: "Agent → MCP", desc: "Weather, events and an itinerary", stage: "MCP", domain: "mcp" },
        { title: "Agent → Website", desc: "Pick a museum, book a ticket", stage: "WEB", domain: "web" },
        { title: "Agent → Agent", desc: "Delegate dinner to Orion", stage: "A2A", domain: "a2a" },
        { title: "Trip ready", desc: "Session completed, report written", stage: "DONE", domain: "core" },
      ],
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
      steps: [
        BOOT_STEP,
        { title: "Get an MCP token", desc: "Token exchange, MCP scopes only", phases: ["AUTH_TOKEN_EXCHANGE"], domain: "auth" },
        { title: "Open the session", desc: "initialize, agree capabilities", phases: ["MCP_INITIALIZE", "CAPABILITY_NEGOTIATION"], domain: "mcp" },
        { title: "Discover", desc: "Tools, user data, prompt template", phases: ["MCP_TOOL_DISCOVERY", "MCP_RESOURCE_READ", "MCP_PROMPT_GET"], domain: "mcp" },
        { title: "Call tools", desc: "Weather, events, itinerary", phases: ["MCP_TOOL_EXEC"], domain: "mcp" },
        { title: "Sampling", desc: "Server asks Muse Atlas's model", phases: ["MCP_SAMPLING"], domain: "mcp" },
        { title: "Close", desc: "End the MCP session", phases: ["MCP_SHUTDOWN"], domain: "mcp" },
        DONE_STEP,
      ],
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
      steps: [
        BOOT_STEP,
        { title: "Get a site token", desc: "Token exchange, web scopes only", phases: ["AUTH_TOKEN_EXCHANGE"], domain: "auth" },
        { title: "Read the rules", desc: "poppy-agent.json, robots.txt", phases: ["WEB_POLICY_CHECK", "CAPABILITY_NEGOTIATION"], domain: "web" },
        { title: "Browse & extract", desc: "Fetch pages, parse JSON-LD", phases: ["WEB_BROWSE_FETCH", "WEB_DOM_EXTRACT", "WEB_NAVIGATE"], domain: "web" },
        { title: "Choose a museum", desc: "Compare ratings", phases: ["WEB_METADATA_INGEST"], domain: "web" },
        { title: "Book a ticket", desc: "Fill and submit the form", phases: ["WEB_INTERACT"], domain: "web" },
        DONE_STEP,
      ],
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
      steps: [
        BOOT_STEP,
        { title: "Discover Orion", desc: "Agent card, capabilities", phases: ["A2A_DISCOVERY", "CAPABILITY_NEGOTIATION"], domain: "a2a" },
        { title: "Get an A2A token", desc: "Token exchange, act claim", phases: ["AUTH_TOKEN_EXCHANGE"], domain: "auth" },
        { title: "Handshake", desc: "X25519 keys, shared secret", phases: ["A2A_HANDSHAKE"], domain: "a2a" },
        { title: "Delegate", desc: "Encrypted task, minimal data", phases: ["A2A_TASK_DELEGATE"], domain: "a2a" },
        { title: "Track & collect", desc: "Poll status, get result", phases: ["A2A_TASK_STATUS", "A2A_TASK_RESULT"], domain: "a2a" },
        { title: "Close", desc: "Discard the channel key", phases: ["A2A_CLOSE"], domain: "a2a" },
        DONE_STEP,
      ],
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
  });
  const views = Object.fromEntries(FLOW_KEYS.map((k) => [k, emptyView()]));
  const ui = {
    tab: "all",
    timer: null,
    domains: new Set(["auth", "mcp", "web", "a2a", "core"]),
    narration: false,
    running: false,
    httpTab: "request", // which part of the HTTP call the inspector shows: request | response | cookies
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
    if (e.noise) return false;
    if (e.banner) return true;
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

    // The bootstrap trace also carries the closing report lines: those belong to the final step.
    let lastScenario = -1;
    events.forEach((e, i) => { if (stageOfTrace[e.traceId] !== "BOOT") lastScenario = i; });
    const ranges = {};
    events.forEach((e, i) => {
      let stage = stageOfTrace[e.traceId] || "BOOT";
      if (stage === "BOOT" && lastScenario >= 0 && i > lastScenario) stage = "DONE";
      e.stage = stage;
      if (!ranges[stage]) ranges[stage] = { first: i, last: i };
      ranges[stage].last = i;
    });

    views[tab] = Object.assign(emptyView(), {
      report, session, events, stageRanges: ranges, t0: events.length ? events[0].ts : 0,
      exchanges, exchangeList,
    });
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
      await loadReport(tab, report);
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
    if (location.hash !== `#${tab}`) history.replaceState(null, "", `#${tab}`);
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

  function stepForward() {
    const v = view();
    const n = v.events.length;
    if (v.cursor >= n) return false;
    const from = v.cursor;
    while (v.cursor < n) {
      v.cursor++;
      if (visible(v.events[v.cursor - 1])) break;
    }
    appendRows(from, v.cursor);
    renderPanels();
    return v.cursor < n;
  }

  function stepBack() {
    const v = view();
    pause();
    while (v.cursor > 0) {
      v.cursor--;
      if (v.cursor === 0 || visible(v.events[v.cursor - 1])) break;
    }
    v.selected = null;
    renderAll();
  }

  function play() {
    const v = view();
    if (!v.events.length) return;
    if (v.cursor >= v.events.length) { v.cursor = 0; v.selected = null; renderAll(); }
    const btn = $("#play");
    btn.classList.add("playing");
    btn.setAttribute("aria-label", "Pause");
    btn.querySelector(".play-label").textContent = "Pause";
    const tick = () => {
      if (!stepForward()) { pause(); return; }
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
    btn.querySelector(".play-label").textContent = v.events.length && v.cursor >= v.events.length ? "Replay" : "Play";
  }

  const isPlaying = () => ui.timer !== null;

  function jumpTo(cursor) {
    const v = view();
    pause();
    v.cursor = Math.max(0, Math.min(cursor, v.events.length));
    v.selected = null;
    renderAll();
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

  function markCurrent() {
    const rows = $("#rows");
    rows.querySelectorAll(".row.current").forEach((r) => r.classList.remove("current"));
    const last = rows.querySelector("button.row:last-of-type");
    if (last) last.classList.add("current");
  }

  function setEmpty() {
    const v = view();
    const empty = $("#empty");
    empty.hidden = v.cursor > 0;
    empty.replaceChildren();
    if (v.events.length) {
      empty.append("Press ", el("strong", null, "Play"), " to replay this run step by step, or run it again.");
    } else {
      empty.append("No run yet for this tab. Press ", el("strong", null, flow().runLabel), ".");
    }
  }

  function appendRows(from, to) {
    const v = view();
    const rows = $("#rows");
    const nearBottom = rows.scrollHeight - rows.scrollTop - rows.clientHeight < 80;
    for (let i = from; i < to; i++) {
      const e = v.events[i];
      if (visible(e)) rows.append(makeRow(e, true));
    }
    markCurrent();
    setEmpty();
    if (nearBottom || isPlaying()) rows.scrollTop = rows.scrollHeight;
  }

  function renderRows() {
    const v = view();
    const rows = $("#rows");
    rows.replaceChildren();
    const frag = document.createDocumentFragment();
    for (let i = 0; i < v.cursor; i++) {
      const e = v.events[i];
      if (visible(e)) frag.append(makeRow(e, false));
    }
    rows.append(frag);
    markCurrent();
    setEmpty();
    rows.style.scrollBehavior = "auto"; // jumps land immediately; playback keeps the smooth scroll
    rows.scrollTop = rows.scrollHeight;
    rows.style.scrollBehavior = "";
  }

  function renderAll() {
    renderRows();
    renderPanels();
    pause();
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
    const vis = v.events.filter(visible);
    const shown = v.events.slice(0, v.cursor).filter(visible).length;
    $("#counter").textContent = `${shown} / ${vis.length}`;
    $("#bar").style.width = v.events.length ? `${(v.cursor / v.events.length) * 100}%` : "0";
  }

  /** Event index range for a step: a whole trace stage, or the events of given phases inside this flow's trace. */
  function stepRange(step) {
    const v = view();
    if (step.stage) return v.stageRanges[step.stage] || null;
    let first = -1, last = -1;
    v.events.forEach((e, i) => {
      if (e.stage === flow().channel && step.phases.includes(e.phase)) {
        if (first < 0) first = i;
        last = i;
      }
    });
    return first < 0 ? null : { first, last };
  }

  function stepStatus(step, r) {
    const v = view();
    const done = v.events.length > 0 && v.cursor >= v.events.length;
    if (!r) return done ? "skipped" : "waiting";
    if (v.cursor > r.last) {
      if (step.stage && ["MCP", "WEB", "A2A"].includes(step.stage)) {
        const s = v.report.scenarios.find((x) => x.channel === step.stage);
        return s && !s.success ? "failed" : "passed";
      }
      if (step.stage === "DONE") return v.report.success ? "passed" : "failed";
      for (let i = r.first; i <= r.last; i++) if (v.events[i].level === "ERROR") return "failed";
      return "passed";
    }
    if (v.cursor > r.first) return "running";
    return "waiting";
  }

  function renderSteps() {
    const v = view();
    const list = $("#stages");
    list.replaceChildren();
    flow().steps.forEach((st, i) => {
      const r = stepRange(st);
      const status = stepStatus(st, r);
      const li = el("li");
      const b = el("button", `stage d-${st.domain}`);
      b.type = "button";
      b.dataset.status = status;
      const label = { waiting: "Waiting", running: "Running", passed: "Done", failed: "Failed", skipped: "Not reached" }[status];
      const kicker = el("span", "kicker");
      const pill = el("span", "state");
      pill.append(el("span", "dot"), document.createTextNode(label));
      kicker.append(el("span", null, `Step ${i + 1}`), pill);
      const scenario = st.stage && v.report && v.report.scenarios.find((s) => s.channel === st.stage);
      const meta = r ? `${r.last - r.first + 1} events${scenario ? ` · ${scenario.durationMs} ms` : ""}` : "—";
      b.append(kicker, el("span", "title", st.title), el("span", "desc", st.desc), el("span", "meta", meta));
      b.title = r ? `Jump to the start of "${st.title}"` : "";
      b.addEventListener("click", () => { if (r) jumpTo(r.first + 1); });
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
    $("#restart").addEventListener("click", () => jumpTo(0));
    $("#end").addEventListener("click", () => jumpTo(view().events.length));
    $("#speed").addEventListener("change", () => { if (isPlaying()) play(); });
    $("#narration").addEventListener("change", (ev) => { ui.narration = ev.target.checked; renderRows(); renderPanels(); });
    $("#rows").addEventListener("click", (ev) => {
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
      else if (ev.key === "ArrowRight") { ev.preventDefault(); pause(); stepForward(); pause(); }
      else if (ev.key === "ArrowLeft") { ev.preventDefault(); stepBack(); }
    });
    window.addEventListener("hashchange", () => {
      const tab = location.hash.slice(1);
      if (FLOWS[tab] && tab !== ui.tab) switchTab(tab);
    });
  }

  async function init() {
    wire();
    const start = location.hash.slice(1);
    switchTab(FLOWS[start] ? start : "all");
    try {
      const report = await api("/api/demo/report");
      setServer(true, "Server connected");
      if (report) {
        const tab = tabForReport(report);
        await loadReport(tab, report);
        if (!$("#goal").dataset.touched && views[tab].session && views[tab].session.goal) {
          $("#goal").value = views[tab].session.goal;
        }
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
