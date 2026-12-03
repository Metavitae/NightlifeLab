/* Nightlife console (Lab 0.1). The MC's phone: the bar seen through the camera, the night's lineup as a pixel tower
 * standing at the MC's spot, the bar's TVs pinned where they hang. Flat sheet for codes, lineup, TVs and tests.
 * Talks to Android through window.NLB (ConsoleActivity); on a computer (?sim) a stand-in plays Android's part.
 */
"use strict";
const $ = id => document.getElementById(id);
const SIM = !window.NLB;

/* ---------------------------------------------------------------- the games (Kithe NL series, Dec 2 2026)
   perMatch = players in one match: a first guess per game, to be replaced by each game's own answer. */
const CATALOG = [
  ["marblation", "Marblation", 4, "com.metavitae.marblation"],
  ["sixsuns", "Six Suns GP", 6, "com.metavitae.impossiblerace"],
  ["casino", "Classic Casino", 6, "com.metavitae.classiccasino"],
  ["thehunt", "The Hunt", 4, "com.metavitae.thehunt"],
  ["rumble", "Rivets & Ropes", 2, "com.metavitae.rumble"],
  ["camufauna", "Camufauna", 4, "com.metavitae.camufauna"],
  ["artar", "ARTAR.io", 2, "com.metavitae.artar"],
  ["artifire", "ARtifire", 4, "com.metavitae.artifire"],
  ["beerfly", "Beerfly", 8, "com.metavitae.beerfly"],
  ["wizzar", "WIZZAR", 2, "com.metavitae.wizzar"],
];
const slug = s => String(s || "").toLowerCase().replace(/[^a-z0-9]/g, "");
function gameFor(any) {
  const k = slug(any);
  return night.games.find(g => g.id === k || slug(g.name) === k || slug(g.pkg) === k || (k && slug(g.name).startsWith(k))) || null;
}

/* ---------------------------------------------------------------- the night (kept on the phone; survives closing the app) */
const KEY = "nl.night.v1";
function today() { const d = new Date(Date.now() - 6 * 3600e3); return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}-${String(d.getDate()).padStart(2, "0")}`; }   // the phone's own clock   // Lab: a bar day starts at 06:00
/** the bar week a bar day is in: the date of its Monday (a week starts Monday 06:00) */
/** Kithe's venue-code server (founder Dec 2 2026: "Small Kithe server"). Empty = Lab: any 8 characters are taken. */
const KITHE = "https://kithe-venues.metavitae.workers.dev";
/** ask Kithe whether this week code is a real bar's code: true / false / null (no answer: offline) */
function kitheCheck(code) {
  const c = new AbortController(); const tm = setTimeout(() => c.abort(), 8000);
  return fetch(`${KITHE}/check?code=${encodeURIComponent(code)}&week=${weekOf(today())}`, { signal: c.signal, cache: "no-store" })
    .then(r => r.json()).then(o => o.wait ? null : o).catch(() => null).finally(() => clearTimeout(tm));
}
function weekOf(day) { const d = new Date(day + "T12:00:00Z"); d.setUTCDate(d.getUTCDate() - (d.getUTCDay() + 6) % 7); return d.toISOString().slice(0, 10); }
/** Kithe's venue code lasts one week (to Monday 06:00); players' codes last one day (to 06:00) */
function weeklyCode() { const c = localStorage.getItem("nl.weekly") || ""; return c && localStorage.getItem("nl.weekly.week") === weekOf(today()) ? c : ""; }
function weeklyExpired() { return !!localStorage.getItem("nl.weekly") && !weeklyCode(); }
function freshNight() {
  return { day: today(), games: CATALOG.map(([id, name, per, pkg]) => Lineup.newGame(id, name, per, pkg)),
           phase: "between", cur: null, liveSince: 0, winners: [], winnersUntil: 0, lastBanner: 0, bannerSeq: 1, banner: null, log: [] };
}
let night;
try { night = JSON.parse(localStorage.getItem(KEY)); } catch (e) { night = null; }
if (!night || !night.games || night.day !== today()) night = freshNight();   // a new bar day (06:00): a new night
for (const [id, name, per, pkg] of CATALOG) if (!night.games.find(g => g.id === id)) night.games.push(Lineup.newGame(id, name, per, pkg));
const save = () => localStorage.setItem(KEY, JSON.stringify(night));
const say = t => { night.log.unshift(new Date().toTimeString().slice(0, 8) + "  " + t); night.log.length = Math.min(night.log.length, 60); };

/* ---------------------------------------------------------------- Android (or the computer stand-in) */
const android = SIM ? simAndroid() : {
  cmd: o => NLB.cmd(JSON.stringify(o)),
  dayCode: w => NLB.dayCode(w || "", today()),
};
let venue = { tracking: false, planes: 0, picture: "none", seen: false, tower: false, tvs: [] };
let peers = { tvs: [], games: [] };
let frame = { blocks: [], tvs: [] };
let setupStep = 1;          // 1 walk, 2 picture, 3 tower, 4 TVs (a new venue)
let addingTv = false;
let setupDone = false;
let server = { url: "", viewers: 0, live: false };   // the TV page this phone serves on the bar's Wi-Fi
let face = false;                                    // this phone shows the TV screen (while casting to a TV)     // a new venue stays in setup until the MC taps Done after the TVs

let safeNative = null;   // Android's camera-hole edges (CSS px), sent when the TV screen turns sideways
window.nl = {
  safe(s) { safeNative = s; if (face) sendSafe(); },
  venue(v) { venue = Object.assign(venue, v); render(); },
  frame(f) { frame = f; placeLabels(); },
  peers(p) { peers = p; renderChips(); if (sheetTab === "tvs") renderPane(); },
  result(r) { onResult(r); },
  join(j) { onJoin(j.game, j.name); },
  /** the game's WATCH screen finished its celebration: "free to go to the next match" */
  free(f) {
    if (typeof f === "string") try { f = JSON.parse(f); } catch (e) { f = {}; }
    const live = night.phase === "live" && night.cur;
    const fg = f.result && gameFor(f.result.game);
    if (live && (!f.match || f.match === night.cur.mid || (fg && fg.id === night.cur.game))) { const g = night.games.find(x => x.id === night.cur.game); endMatch(g, f.result || null, true); toast("Free", `${g.name} is done. Next: ${slotText(Lineup.next(night))}`); }
    else { say("free notice for a match that already ended"); save(); }
    if (face) showFace(true);
  },
  server(sv) { const was = server.feed; server = sv; if (sv.feed && !was) say("live picture arriving from the game"); renderChips(); if (sheetTab === "tvs") renderPane(); onReady(sv.ready || []); },
  miss(what) { toast("Try again", { tower: "No floor or counter found there yet. Walk a little and aim at it again.", tv: "Nothing found there. Aim at the TV screen again.",
    detail: "That picture has too little detail. Pick a busier poster or painting.", picture: "The camera didn't catch it. Hold still and try again." }[what] || "Try again."); },
};

/* ---------------------------------------------------------------- the lineup and the TVs */
function order() { return Lineup.ranked(night); }
function current() { return night.phase === "live" ? night.cur : Lineup.next(night); }
function colourOf(i, n) { return ["var(--p1)", "var(--p2)", "var(--p3)", "var(--p4)", "var(--p5)"][n <= 1 ? 4 : Math.round(i / (n - 1) * 4)]; }
function slotText(s) { return s ? `${s.name} · ${s.label}` : "Nothing yet: players pick their games"; }

function pushTower() {
  const o = order(), live = night.phase === "live" && night.cur ? night.cur.game : null, nx = Lineup.next(night);
  android.cmd({ do: "tower", blocks: o.map((g, i) => ({ id: g.id, players: g.players.length, c: n5(i, o.length),
    state: g.finalPlayed ? "done" : g.id === live ? "now" : (nx && nx.game === g.id && !live) ? "next" : "wait" })) });
}
const n5 = (i, n) => n <= 1 ? 4 : Math.round(i / (n - 1) * 4);

/** what every TV shows; Android sends it to the TV devices every second */
function pushTv() {
  const now = Date.now();
  const cur = night.phase === "live" ? night.cur : null;
  const nx = cur ? Lineup.after(night, cur) : Lineup.next(night);
  const g = cur && night.games.find(x => x.id === cur.game);
  if (night.banner && night.banner.until < now) night.banner = null;
  const st = {
    v: 1, phase: night.phase === "live" ? "live" : (night.winnersUntil > now ? "winners" : "between"),
    now: cur ? { game: cur.game, match: cur.mid || "", name: cur.name, label: cur.label, pkg: g ? g.pkg : "" } : null,
    next: nx ? { name: nx.name, label: nx.label, finale: nx.finale } : null,
    winners: night.winnersUntil > now ? night.winners : [], title: night.winnersUntil > now ? night.winnersTitle : "",
    banner: night.banner ? { id: night.banner.id, text: night.banner.text, secs: Math.max(1, Math.round((night.banner.until - now) / 1000)) } : null,
    lineup: order().map(x => ({ name: x.name, players: x.players.length, done: x.finalPlayed })),
    live: !!server.feed,                     // a live picture exists (a phone's view of the match)
    feed: !!server.feed,                     // a game is sending its own picture
    onAir: server.onAir || "",               // whose view it is (a player's or a spectator's phone)
  };
  android.cmd({ do: "tv", state: st });
  const fr = $("faceFrame"); if (fr && fr.contentWindow) fr.contentWindow.postMessage(st, "*");
  renderFaceBar(st);
  return st;
}
/** the lower banner on the TVs (founder: "the next one to come as a lower banner, every now and then and right after the end of a match") */
function banner(text, secs) { night.banner = { id: night.bannerSeq++, text, until: Date.now() + secs * 1000 }; night.lastBanner = Date.now(); save(); pushTv(); }
function nextBannerText() {
  const cur = night.phase === "live" ? night.cur : null;
  const nx = cur ? Lineup.after(night, cur) : Lineup.next(night);
  return nx ? `Next · ${nx.name} · ${nx.label}` : "That was the last competition tonight";
}

/* ---------------------------------------------------------------- games waiting for the MC (founder 12-03)
 * "The games connected to NL should start when the MC says so." A game at the bar never starts by itself: it says
 * POST /ready, the console shows "<game> is ready", the MC taps Start, /match names it and the game goes. */
let ready = [];   // [{id, phone, players}]
function playSlot(g) {
  const s = Lineup.slotFor(night, g.id);
  if (s) return s;
  const n = (g.extra || 0) + 1;   // finished tonight, or too few sign-ups: an extra round, the lineup untouched
  return { game: g.id, name: g.name, final: false, extra: true, n, of: 0, label: g.finalPlayed ? `Extra round ${n}` : "Free play" };
}
function startGame(g) {
  if (night.phase === "live" && night.cur) endMatch(null, null);   // the MC moved on: the match on air ends here
  const s = playSlot(g);
  night.seq = (night.seq || 0) + 1; s.mid = "m" + night.seq;
  night.phase = "live"; night.cur = s; night.liveSince = Date.now(); night.lastBanner = Date.now(); night.winnersUntil = 0;
  say(`START ${s.name} · ${s.label}`); save(); pushTower(); pushTv(); render(); flash($("night"));
}
function onReady(list) {
  const now = list.map(r => ({ g: gameFor(r.game), phone: r.phone || "", players: r.players || [] })).filter(r => r.g)
    .map(r => ({ id: r.g.id, phone: r.phone, players: r.players }));
  const was = ready.map(r => r.id).join();
  ready = now; now.forEach(r => markSeen(r.id));
  for (const r of now) if (!was.split(",").includes(r.id)) { say(`${r.id} is ready`); toast("Ready", `${night.games.find(g => g.id === r.id).name} is ready · tap Start`); }
  if (ready.map(r => r.id).join() !== was) renderReady();
}
function renderReady() {
  const box = $("playing"); if (!box) return;
  const cur = night.phase === "live" && night.cur ? night.cur.game : null;
  const rs = ready.filter(r => r.id !== cur);
  box.hidden = !rs.length; box.innerHTML = "";
  for (const r of rs) {
    const g = night.games.find(x => x.id === r.id);
    const row = document.createElement("div"); row.className = "pl stepped";
    const who = r.players.length ? ` · ${r.players.length} player${r.players.length > 1 ? "s" : ""}` : "";
    row.innerHTML = `<span class="dot" aria-hidden="true"></span><span class="t"><b>${esc(g.name)}</b> is ready${esc(who)}</span>`;
    const b = document.createElement("button"); b.className = "btn hot stepped"; b.textContent = cur ? "Start instead" : "Start";
    b.onclick = () => cur ? twoTapStart(g) : startGame(g); row.appendChild(b); box.appendChild(row);
  }
}
let armedStart = null;
function twoTapStart(g) {   // something is on air: a second tap within 3 s, so a match is never ended by a slip
  if (armedStart === g.id) { armedStart = null; startGame(g); return; }
  armedStart = g.id; toast("Sure?", `Tap again to end ${night.cur.name} and start ${g.name}`);
  setTimeout(() => { if (armedStart === g.id) armedStart = null; }, 3000);
}

function startMatch() {
  const s = Lineup.next(night); if (!s) return;
  night.seq = (night.seq || 0) + 1; s.mid = "m" + night.seq;
  night.phase = "live"; night.cur = s; night.liveSince = Date.now(); night.lastBanner = Date.now(); night.winnersUntil = 0;
  say(`START ${s.name} · ${s.label}`); save(); pushTower(); pushTv(); render(); flash($("night"));
}
/** a match ended: counted as it actually happened (a game's result, or the MC tapped "Match over") */
function endMatch(game, result, celebrated) {
  const g = game || (night.cur && night.games.find(x => x.id === night.cur.game)); if (!g) return;
  const isCur = night.cur && night.cur.game === g.id;
  const label = isCur ? night.cur.label : null;
  // only a match the MC started moves the lineup (founder 12-03); anything else is kept as an extra round
  const extra = !isCur || night.cur.extra;
  // a game played outside the plan (finished tonight, or too few sign-ups): kept as an extra round, the lineup untouched
  const r = extra ? null : Lineup.finish(night, g.id, result || null) || (result || isCur ? null : false);
  if (r === false) { say(`Match over for ${g.name}: it had already finished tonight`); save(); return; }
  if (!r) { g.extra = (g.extra || 0) + 1; if (result) g.results.push(result); }
  const fin = !!(r && r.final);
  const mid = night.cur && night.cur.game === g.id ? night.cur.mid : null;
  if (night.phase === "live" && night.cur && night.cur.game === g.id) { night.phase = "between"; night.cur = null; }
  night.winners = result && result.players ? result.players.filter(p => p.place && p.place <= 3).sort((a, b) => a.place - b.place).slice(0, 3) : [];
  night.winnersTitle = `${g.name} · ${label || (r ? (fin ? "Final" : "Match") : "Extra round")} winners`;
  // the game already celebrated on the TV (its WATCH screen): straight to what's next; otherwise Nightlife's podium for 25 s
  night.winnersUntil = celebrated ? 0 : Date.now() + 25000;
  night.lastEnd = { game: g.id, mid, at: Date.now() };
  say(`END ${g.name}${fin ? " (final)" : r ? "" : " (extra round)"}${night.winners.length ? " · winner " + night.winners[0].name : ""}${celebrated ? " · game says free" : ""}`);
  save(); banner(nextBannerText(), 25); pushTower(); render(); flash($("night"));
}
function onResult(r) {
  const g = gameFor(r.game) || (night.phase === "live" && night.cur ? night.games.find(x => x.id === night.cur.game) : null);
  if (g) markSeen(g.id);
  if (!g) { say("a result for an unknown game: " + String(r.game || "?").slice(0, 30)); save(); renderPane(); return; }
  const live = night.phase === "live" && night.cur && night.cur.game === g.id;
  const le = night.lastEnd;
  // the result of the match that just ended (it ended by the game's "free" notice or by Match over): kept, never counted twice
  if (!live && le && le.game === g.id && Date.now() - le.at < 5 * 60000) {
    say(`result for ${g.name}'s match that just ended${r.players && r.players[0] ? " · winner " + r.players.slice().sort((a, b) => a.place - b.place)[0].name : ""}`);
    const gg = night.games.find(x => x.id === g.id); if (gg && !gg.results.includes(r)) gg.results.push(r);
    save(); renderPane(); return;
  }
  endMatch(g, r);   // a live match ended, or a match happened without Start: counted as it happened
}
function onJoin(gameName, player) {
  const g = gameFor(gameName); if (!g) return;
  markSeen(g.id);
  const ch = Lineup.join(night, g.id, player || "Player", Date.now()); if (!ch) return;
  say(`JOIN ${g.name}: ${player} (${ch.players})`);
  let msg = null;
  if (ch.climbed && ch.isFinale) msg = `${g.name} climbs to THE BIG FINALE`;
  else if (ch.climbed) msg = `${g.name} climbs the lineup`;
  if (ch.moreRounds > 0) msg = (msg ? msg + " · " : `${g.name}: `) + `${ch.moreRounds === 1 ? "one more round" : ch.moreRounds + " more rounds"} tonight`;
  if (ch.players === Lineup.MIN_PLAYERS) msg = `${g.name} joins tonight's competitions`;
  save(); pushTower();
  if (msg) { toast("Lineup", msg); banner(msg, 10); } else pushTv();
  render();
}

/* every second: the TVs' timed parts (banner every 90 s while a match is live; winners for 25 s after it) */
/** today's player code to the door, so games can check it (GET /code); sent only when it changes */
let codeSent = null;
function nextSix() { const d = new Date(Date.now() - 6 * 3600e3); d.setHours(0, 0, 0, 0); d.setDate(d.getDate() + 1); d.setHours(6); return d; }
function pushCode() {
  const w = weeklyCode(), code = w ? android.dayCode(w) : "", until = code ? nextSix().toISOString() : "";
  if (code + until === codeSent) return; codeSent = code + until; android.cmd({ do: "code", code, until });
}
/** a week code typed while offline: checked with Kithe every 10 minutes until Kithe answers */
setInterval(async () => {
  if (!KITHE || !weeklyCode() || localStorage.getItem("nl.weekly.ok") !== "0") return;
  const r = await kitheCheck(weeklyCode()); if (!r) return;
  if (r.ok) { localStorage.setItem("nl.weekly.ok", "1"); localStorage.setItem("nl.weekly.venue", r.venue || ""); say("week code checked with Kithe"); }
  else { ["nl.weekly", "nl.weekly.week", "nl.weekly.ok", "nl.weekly.venue"].forEach(k => localStorage.removeItem(k)); say("Kithe said the week code is not real: removed"); toast("Codes", "Kithe doesn't know this week's code. Enter the right one in Codes."); }
  save(); if (sheetOpen) renderPane();
}, 600000);
setInterval(() => {
  const now = Date.now(); pushCode();
  if (night.day !== today() && night.phase !== "live") { night = freshNight(); save(); pushTower(); render(); if (sheetOpen) renderPane(); }
  if (night.phase === "live" && now - night.lastBanner > 90000) banner(nextBannerText(), 12);
  else pushTv();
  if (night.winnersUntil && now > night.winnersUntil) { night.winnersUntil = 0; save(); render(); }
}, 1000);

/* ---------------------------------------------------------------- screen */
function renderChips() {
  const located = venue.seen;
  $("cVenue").classList.toggle("on", located);
  $("cVenue").lastElementChild.textContent = venue.noAr ? "No AR · night only" : located ? "Venue" : venue.picture === "saved" ? "Find venue" : "No venue";
  const n = server.viewers || 0;
  $("cTv").classList.toggle("on", n > 0);
  $("cTv").lastElementChild.textContent = n ? `TV page · ${n}` : "TV page";
}

function guide(step, of, title, text, btns, opts) {
  $("guide").style.display = ""; $("night").style.display = "none";
  $("gStep").textContent = of ? `Step ${step} of ${of}` : step;
  $("gTitle").textContent = title; $("gText").textContent = text;
  const b = $("gBtns"); b.innerHTML = "";
  for (const [label, cls, fn, dis] of btns) { const e = document.createElement("button"); e.className = "btn stepped " + (cls || ""); e.textContent = label; e.disabled = !!dis; e.onclick = fn; b.appendChild(e); }
  $("square").style.display = opts && opts.square ? "block" : "none";
  $("aim").style.display = opts && opts.aim ? "block" : "none";
}

function render() {
  renderChips();
  if (venue.noAr) {                     // a phone without Google AR: no venue scan, the night works the same
    $("guide").style.display = "none"; $("square").style.display = "none"; $("aim").style.display = "none";
    $("night").style.display = "block"; renderNight(); if (sheetOpen) renderPane(); return;
  }
  if (venue.failed) { guide("Can't start", 0, "Google AR didn't start", "This phone needs Google Play Services for AR. The diary has the reason: " + venue.failed + ".", []); return; }
  const newVenue = venue.picture === "none" || venue.picture === "learning" || (venue.picture === "learned" && !setupDone);
  if (venue.picture === "saved" && !venue.seen) {
    setupStep = 0; addingTv = false;
    guide("Tonight", 0, "Look at the venue picture", "Point the phone at the bar's picture so the console finds the room.",
      [["Start over", "", () => { android.cmd({ do: "forget" }); setupStep = 1; setupDone = false; }]], { square: true });
  } else if (newVenue || addingTv) {
    if (setupStep < 1 && !addingTv) setupStep = 1;
    if (addingTv) setupStep = 4;
    if (setupStep === 1) guide(1, 4, "Walk around the bar", `Slowly, pointing at the floor, the counters and the walls. Surfaces found: ${venue.planes}.`,
      [["Next", "hot", () => { setupStep = 2; render(); }, venue.planes < 1]]);
    else if (setupStep === 2) guide(2, 4, venue.picture === "learning" ? "Hold still…" : "Photograph the venue picture",
      venue.picture === "learning" ? "Learning the picture. Keep it inside the square." : "A poster or painting that never moves, with lots of detail. Fill the square with it.",
      [["Remember this picture", "hot", () => android.cmd({ do: "picture" }), venue.picture === "learning"], ["Back", "", () => { setupStep = 1; render(); }]], { square: true });
    else if (setupStep === 3) guide(3, 4, "Where does the lineup stand?", "Aim at the counter or floor near the MC's spot, then tap Place.",
      [["Place it here", "hot", () => android.cmd({ do: "placeTower" })]], { aim: true });
    else guide(4, 4, "Point at each TV", `Aim at a TV screen and tap Add TV. TVs pinned: ${venue.tvs.length}.`,
      [["Add TV", "hot", () => android.cmd({ do: "addTv" })], ["Done", "", () => { addingTv = false; setupDone = true; setupStep = 0; render(); }, !venue.tvs.length]], { aim: true });
    if (venue.picture === "learned" && setupStep === 2) { setupStep = 3; render(); }
    if (venue.tower && setupStep === 3) { setupStep = 4; render(); }
  } else {
    $("guide").style.display = "none"; $("square").style.display = "none"; $("aim").style.display = "none";
    $("night").style.display = "block";
    renderNight();
  }
  if (sheetOpen) renderPane();
}

/* ---------------------------------------------------------------- simple mode (founder 12-03: "a very clear and SIMPLE way")
 * The MC's whole night on one screen: today's code, one big button per game, Stop, TV. Everything else is under More.
 * A game shows here once it has talked to Nightlife (sign-up, ready, result, picture); "All games" shows the rest. */
const SEEN = "nl.seen";
function seenIds() { try { return JSON.parse(localStorage.getItem(SEEN)) || ["marblation", "beerfly", "sixsuns"]; } catch (e) { return ["marblation", "beerfly", "sixsuns"]; } }
function markSeen(id) { const s = seenIds(); if (id && !s.includes(id)) { s.push(id); localStorage.setItem(SEEN, JSON.stringify(s)); render(); } }
let allGames = false;
function playNow(g) { startGame(g); showFace(true); }   // the race goes straight to the TV (the Roku shows this phone)
function renderNight() {
  const live = night.phase === "live" ? night.cur : null;
  const nx = live ? Lineup.after(night, live) : Lineup.next(night);
  $("nowV").innerHTML = live ? `${esc(live.name)}<small>on the TV now</small>` : (night.winnersUntil > Date.now() ? `${esc(night.winnersTitle || "Winners")}<small>on the TV</small>` : "Pick a game");
  $("nextLine").style.display = !nx || live ? "none" : "";
  $("nextV").textContent = slotText(nx);
  const w = weeklyCode(); $("tcV").textContent = w ? android.dayCode(w) : "Set it in More";
  $("tcV").classList.toggle("none", !w);
  const b = $("nightBtns"); b.innerHTML = "";
  const add = (label, cls, fn) => { const e = document.createElement("button"); e.className = "btn stepped " + cls; e.textContent = label; e.onclick = fn; b.appendChild(e); return e; };
  if (live) {
    add(`■ Stop ${live.name}`, "dark wide", () => endMatch(null, null));
    add("Show the TV", "wide", () => showFace(true));
  } else {
    const seen = seenIds();
    const list = night.games.filter(g => allGames || seen.includes(g.id));
    for (const g of list) add(`▶ ${g.name}`, "hot", () => playNow(g));
    add(allGames ? "Fewer games" : "All games", "small", () => { allGames = !allGames; renderNight(); });
    add("Show the TV", "small", () => showFace(true));
  }
  renderReady();
}

/* labels next to the tower's blocks and the TVs, at the screen points Android projects for them */
function placeLabels() {
  const host = $("labels"), o = order(), live = night.phase === "live" && night.cur ? night.cur.game : null, nx = Lineup.next(night);
  const want = new Set();
  for (const b of frame.blocks || []) {
    const g = night.games.find(x => x.id === b.id); if (!g) continue;
    const key = "b-" + b.id; want.add(key);
    let e = host.querySelector(`[data-k="${key}"]`);
    if (!e) { e = document.createElement("div"); e.dataset.k = key; e.className = "lab stepped"; e.innerHTML = '<div class="sw"></div><div><div class="t"></div><div class="s"></div></div>'; e.onclick = () => openSheet("lineup"); host.appendChild(e); }
    const i = o.indexOf(g), last = i === o.length - 1;
    e.querySelector(".sw").style.background = colourOf(i, o.length);
    e.querySelector(".t").textContent = g.name;
    e.querySelector(".s").textContent = g.finalPlayed ? "done tonight" : `${g.players.length} players · ${g.id === live ? "now" : nx && nx.game === g.id ? "next" : (last ? "big finale" : `#${i + 1}`)}`;
    e.classList.toggle("now", g.id === live); e.classList.toggle("done", g.finalPlayed); e.classList.toggle("hidden", !b.vis);
    e.style.left = b.x + "px"; e.style.top = b.y + "px";
  }
  for (const t of frame.tvs || []) {
    const key = "t-" + t.id; want.add(key);
    let e = host.querySelector(`[data-k="${key}"]`);
    if (!e) { e = document.createElement("div"); e.dataset.k = key; e.className = "lab tv stepped"; e.innerHTML = '<div class="sw band"></div><div><div class="t"></div><div class="s"></div></div>'; e.onclick = () => openSheet("tvs"); host.appendChild(e); }
    const tv = venue.tvs.find(x => x.id === t.id);
    e.querySelector(".t").textContent = tv ? tv.name : "TV";
    const st = night.phase === "live" && night.cur ? `live · ${night.cur.name}` : night.winnersUntil > Date.now() ? "winners" : "next up";
    e.querySelector(".s").textContent = st;
    e.classList.toggle("hidden", !t.vis);
    e.style.left = t.x + "px"; e.style.top = t.y + "px";
  }
  for (const e of [...host.children]) if (!want.has(e.dataset.k)) e.remove();
}

/* ---------------------------------------------------------------- the TV screen on this phone (while it's cast to a TV) */
function showFace(on) {
  face = on; $("face").style.display = on ? "block" : "none";
  $("toast").style.display = "none";                       // MC messages never show on the TV screen
  setTimeout(sendSafe, 400);
  android.cmd({ do: "face", on });
  if (on) { pushTv(); Pixel.reveal($("face"), { size: 28, ms: 260, color: "#14110F" }); }
}
/** tell the TV screen which edges the camera hole takes, so words stay clear of it while the colours reach the edge */
function sendSafe() {
  const pr = document.createElement("div"); pr.style.cssText = "position:fixed;padding-left:env(safe-area-inset-left);padding-right:env(safe-area-inset-right)";
  document.body.appendChild(pr); const cs = getComputedStyle(pr); const sn = safeNative || { l: 0, r: 0 };
  const safe = { l: Math.max(parseFloat(cs.paddingLeft) || 0, sn.l || 0), r: Math.max(parseFloat(cs.paddingRight) || 0, sn.r || 0) }; pr.remove();
  const fr = $("faceFrame"); if (fr && fr.contentWindow) fr.contentWindow.postMessage({ safe }, "*");
}
addEventListener("resize", () => { if (face) setTimeout(sendSafe, 200); });
function renderFaceBar(st) {
  const b = $("faceBar"); if (!b) return;
  const nx = Lineup.next(night), live = night.phase === "live";
  b.innerHTML = "";
  const add = (label, cls, fn) => { const e = document.createElement("button"); e.className = "btn stepped " + cls; e.textContent = label; e.onclick = fn; b.appendChild(e); };
  if (live) add("Match over", "dark", () => endMatch(null, null));
  else if (nx) add(`Start · ${nx.name}`, "hot", startMatch);
  add("Console", "", () => showFace(false));
}

/* ---------------------------------------------------------------- the sheet */
let sheetOpen = false, sheetTab = "codes";
const TABS = [["codes", "Codes"], ["lineup", "Lineup"], ["tvs", "TVs"], ["test", "Test"]];
function openSheet(tab) { sheetTab = tab || sheetTab; sheetOpen = true; $("sheet").classList.add("open"); $("scrim").classList.add("on"); renderPane(); }
function closeSheet() { sheetOpen = false; $("sheet").classList.remove("open"); $("scrim").classList.remove("on"); }
$("scrim").onclick = closeSheet;
$("sheetX").onclick = closeSheet;
$("handle").onclick = () => openSheet();
function renderTabs() {
  const t = $("tabs"); t.innerHTML = "";
  for (const [k, label] of TABS) { const b = document.createElement("button"); b.className = "stepped"; b.role = "tab"; b.textContent = label; b.setAttribute("aria-selected", k === sheetTab); b.onclick = () => { sheetTab = k; renderPane(); }; t.appendChild(b); }
}
const esc = s => String(s).replace(/[&<>"]/g, c => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;" })[c]);
let armed = null;   // a two-tap button waiting for its second tap
function twoTap(id, fn) { if (armed === id) { armed = null; fn(); } else { armed = id; setTimeout(() => { if (armed === id) { armed = null; renderPane(); } }, 3000); } renderPane(); }

function renderPane() {
  renderTabs();
  const p = $("pane");
  if (sheetTab === "codes") {
    const weekly = weeklyCode(), old = weeklyExpired();
    const code = weekly ? android.dayCode(weekly) : "";
    p.innerHTML = `
      <div class="sec"><h3>Today's player code</h3>
        ${code ? `<div class="big stepped">${esc(code)}</div><p class="note">Say it aloud and show it. Players type it in their game. It lasts today only: a new one comes at 6:00.</p>`
               : `<p class="note">${old ? "Last week's code from Kithe has run out." : ""} Enter this week's code from Kithe first.</p>`}</div>
      <div class="sec"><h3>This week's code from Kithe</h3>
        <div class="codeRow"><input class="f stepped" id="weekly" maxlength="12" placeholder="8 letters" value="${esc(weekly)}" type="${weekly ? "password" : "text"}" autocomplete="off" autocapitalize="characters" spellcheck="false">
          ${weekly ? `<button class="btn stepped" id="showWeekly" aria-pressed="false">Show</button>` : ""}</div>
        <p class="note" id="weeklyNote">${weekly ? "Good until Monday 6:00, then Kithe sends the next one." : "Lasts one week, to Monday 6:00."}
          ${!KITHE ? " Lab: not checked with Kithe yet; any 8 letters or numbers work."
            : weekly && localStorage.getItem("nl.weekly.ok") === "1" ? ` Checked with Kithe: ${esc(localStorage.getItem("nl.weekly.venue") || "")}.`
            : weekly ? " Not checked with Kithe yet (no internet): it works for now and is checked again when the phone is online." : ""}</p>
        <div style="margin-top:12px"><button class="btn hot stepped" id="saveWeekly">Save</button></div></div>
      <div class="sec"><h3>QR to the games</h3><p class="note">Comes when the games page exists.</p></div>`;
    // the week code stays hidden (a TV mirroring this phone would show it to guests); Show reveals it for 5 s
    if ($("showWeekly")) $("showWeekly").onclick = () => { const i = $("weekly"), b = $("showWeekly"), on = i.type === "password";
      i.type = on ? "text" : "password"; b.textContent = on ? "Hide" : "Show"; b.setAttribute("aria-pressed", on);
      clearTimeout(window.hideWeeklyT); if (on) window.hideWeeklyT = setTimeout(() => { if ($("weekly")) { $("weekly").type = "password"; $("showWeekly").textContent = "Show"; } }, 5000); };
    $("saveWeekly").onclick = async () => {
      const v = $("weekly").value.replace(/\s/g, "").toUpperCase(); if (v.length < 8) { $("weekly").focus(); return; }
      const keep = (ok, venue) => { localStorage.setItem("nl.weekly", v); localStorage.setItem("nl.weekly.week", weekOf(today()));
        localStorage.setItem("nl.weekly.ok", ok); localStorage.setItem("nl.weekly.venue", venue || ""); renderPane(); };
      if (!KITHE) return keep("1", "");
      $("saveWeekly").disabled = true; $("weeklyNote").textContent = "Checking with Kithe…";
      const r = await kitheCheck(v);
      if (r && r.ok) keep("1", r.venue);
      else if (r) { $("saveWeekly").disabled = false; $("weeklyNote").textContent = "Kithe doesn't know this code for this week. Check the letters, or ask Kithe."; flash($("weeklyNote")); }
      else keep("0", "");
    };
  } else if (sheetTab === "lineup") {
    const o = order(), cur = current();
    const rows = o.map((g, i) => `<div class="item"><div class="sw stepped" style="background:${colourOf(i, o.length)}"></div>
      <div><div class="t">${i + 1}. ${esc(g.name)} ${i === o.length - 1 ? '<span class="pill">Finale</span>' : ""}</div>
      <div class="s">${g.players.length} players · ${g.finalPlayed ? "done" : `${g.qualsPlayed + (g.finalPlayed ? 1 : 0)} of ${Lineup.matchesTotal(g)} played`}${cur && cur.game === g.id ? " · " + (night.phase === "live" ? "now" : "next") : ""}</div></div><div></div></div>`).join("");
    const waiting = night.games.filter(g => g.players.length === 1).map(g => esc(g.name)).join(", ");
    p.innerHTML = `<div class="sec"><h3>Tonight's order (first to big finale)</h3>${rows || '<p class="note">No game has 2 players yet.</p>'}
      ${waiting ? `<p class="note">Waiting for a second player: ${waiting}.</p>` : ""}</div>
      <div class="sec"><h3>What happened</h3><p class="note" style="white-space:pre-line">${esc(night.log.slice(0, 12).join("\n")) || "Nothing yet."}</p></div>
      <div class="sec"><button class="btn stepped ${armed === "new" ? "dark" : ""}" id="newNight">${armed === "new" ? "Tap again: clear tonight" : "New night"}</button></div>`;
    $("newNight").onclick = () => twoTap("new", () => { night = freshNight(); save(); pushTower(); pushTv(); render(); });
  } else if (sheetTab === "tvs") {
    const pins = venue.tvs.map(t => `<div class="item"><div class="sw stepped" style="background:var(--ink)"></div><div><div class="t">${esc(t.name)}</div><div class="s">pinned in the room</div></div>
      <button class="btn stepped" data-rm="${t.id}">${armed === "rm" + t.id ? "Tap again" : "Remove"}</button></div>`).join("");
    p.innerHTML = `<div class="sec"><h3>1 · Cast this phone to the TV</h3>
        <p class="note">Android's Cast button (quick settings), pick the TV. Then tap TV screen: between matches the TV shows what's next, during a match the live picture from the players' phones.</p>
        <div style="margin-top:12px"><button class="btn hot stepped" id="faceOn">TV screen</button></div></div>
      <div class="sec"><h3>2 · Or the TV's web browser</h3>
        ${server.url ? `<div class="big stepped" style="font-size:22px">${esc(server.url.replace(/^http:\/\//, ""))}</div>
          <p class="note">Type this in the TV's browser (same Wi-Fi). ${server.viewers ? server.viewers + " watching now." : "Nobody watching yet."}</p>`
          : `<p class="note">This phone isn't on a Wi-Fi network yet.</p>`}
        <p class="note">Live picture of the match: ${server.feed ? "arriving" + (server.onAir ? " · " + esc(server.onAir) + "'s view" : "") : "none yet"}. It comes from the players' and spectators' own phones.</p></div>
      ${venue.noAr ? '<div class="sec"><h3>TVs pinned in the room</h3><p class="note">This phone has no Google AR, so TVs are not pinned in the room. Cast and the browser work the same.</p></div>' : `<div class="sec"><h3>TVs pinned in the room</h3>${pins || '<p class="note">None pinned.</p>'}
        <div style="margin-top:12px; display:flex; gap:12px; flex-wrap:wrap"><button class="btn stepped" id="addTv">Pin another TV</button>
        <button class="btn stepped" id="forget">${armed === "forget" ? "Tap again: new scan" : "Scan the venue again"}</button></div></div>`}`;
    p.querySelectorAll("[data-rm]").forEach(b => b.onclick = () => twoTap("rm" + b.dataset.rm, () => android.cmd({ do: "removeTv", id: +b.dataset.rm })));
    $("faceOn").onclick = () => { closeSheet(); showFace(true); };
    if ($("addTv")) $("addTv").onclick = () => { addingTv = true; closeSheet(); render(); };
    if ($("forget")) $("forget").onclick = () => twoTap("forget", () => { android.cmd({ do: "forget" }); setupStep = 1; setupDone = false; closeSheet(); });
  } else {
    const names = ["Ana", "Leo", "Mia", "Sam", "Iris", "Teo", "Luz", "Max", "Eva", "Gus", "Noa", "Ray"];
    const rows = night.games.map(g => `<div class="item"><div class="sw stepped" style="background:var(--cream2)"></div><div><div class="t">${esc(g.name)}</div><div class="s">${g.players.length} players · ${g.perMatch} per match (guess)</div></div>
      <button class="btn stepped" data-join="${g.id}">+1 player</button></div>`).join("");
    p.innerHTML = `<div class="sec"><h3>Pretend players sign up</h3><p class="note">Until the games send real sign-ups.</p>${rows}</div>
      <div class="sec"><h3>Pretend a result arrives</h3><button class="btn hot stepped" id="fakeRes" ${night.phase === "live" ? "" : "disabled"}>Result for the live match</button>
      <p class="note">Real results come from the games through Kithe Link (Link Lab's result test works too).</p></div>`;
    p.querySelectorAll("[data-join]").forEach(b => b.onclick = () => { const g = night.games.find(x => x.id === b.dataset.join); onJoin(g.name, names[g.players.length % names.length] + (g.players.length >= names.length ? g.players.length : "")); renderPane(); });
    $("fakeRes").onclick = () => { const g = night.games.find(x => x.id === night.cur.game); const ps = g.players.slice(0, g.perMatch); onResult({ game: g.id, players: ps.map((n, i) => ({ name: n, place: i + 1 })) }); renderPane(); };
  }
}

/* ---------------------------------------------------------------- announcements and pixel moments */
let toastT = 0;
function toast(k, t) {
  if (face) return;                                          // the TV screen is showing: messages wait for the console
  $("toastK").textContent = k; $("toastT").textContent = t;
  const e = $("toast"); e.style.display = "block"; Pixel.reveal(e, { size: 12, ms: 220, color: "var(--p3)" });
  clearTimeout(toastT); toastT = setTimeout(() => (e.style.display = "none"), 4000);
}
function flash(el) { if (el && el.offsetParent) Pixel.reveal(el, { size: 14, ms: 240, color: "var(--p2)" }); }

/* ---------------------------------------------------------------- computer stand-in for Android (?sim) */
function simAndroid() {
  document.body.classList.add("sim");
  const q = new URLSearchParams(location.search);
  setTimeout(() => {
    if (q.get("sim") === "ready") { nl.venue({ tracking: true, planes: 6, picture: "saved", seen: true, tower: true, tvs: [{ id: 1, name: "TV 1" }, { id: 2, name: "TV 2" }] }); nl.peers({ tvs: [{ name: "TV · POCO", via: "venue Wi-Fi" }], games: [] }); }
    else nl.venue({ tracking: true, planes: q.get("sim") === "new" ? 0 : 3 });
  }, 50);
  if (q.get("sim") === "ready" && !localStorage.getItem("nl.simSeeded")) {
    localStorage.setItem("nl.simSeeded", "1");
    const seed = { marblation: 9, rumble: 5, casino: 2, beerfly: 3, camufauna: 1 };
    let t = 1; for (const [id, k] of Object.entries(seed)) for (let i = 0; i < k; i++) Lineup.join(night, id, id + i, t++);
    save();
  }
  setInterval(() => {   // fake projections: the tower stands left of centre, TVs up high
    const o = order(), W = innerWidth, H = innerHeight;
    nl.frame({ blocks: o.map((g, i) => ({ id: g.id, x: W * 0.36, y: H * 0.62 - i * 44, vis: true })),
               tvs: venue.tvs.map((t, i) => ({ id: t.id, x: W * (0.3 + i * 0.4), y: H * 0.2, vis: true })) });
  }, 200);
  setTimeout(() => nl.server({ url: "http://192.168.1.74:8088", viewers: 1, live: false }), 80);
  return { cmd: o => { if (o.do !== "tv" && o.do !== "tower") console.log("NLB.cmd", JSON.stringify(o)); window.lastTv = o.do === "tv" ? o.state : window.lastTv; },
           dayCode: w => String(Math.abs([...(w + today())].reduce((h, c) => (h * 31 + c.charCodeAt(0)) | 0, 7)) % 10000).padStart(4, "0") };
}

render(); pushTower(); pushTv();
