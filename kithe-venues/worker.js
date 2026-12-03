/**
 * Kithe venue codes (founder Dec 2 2026: "The venue codes from Us last for one week"; route: a small Kithe server).
 * - One 8-character code per bar per week. A week runs Monday 06:00 to Monday 06:00, Mexico City time (UTC-6, no DST).
 * - Codes are worked out, never stored: HMAC-SHA256(KITHE_KEY, "<bar id>|<week Monday>"), 8 characters from the
 *   no-mix-up alphabet. KITHE_KEY is a Cloudflare secret; nobody types it.
 * - The bars are kept in KV (key "venues"): [{id, name, active}]. A bar that stops paying: switch it off, it gets no code.
 *
 *   GET  /check?code=ABCD2345&week=2026-11-30   (the console, once when the MC types the code)
 *        -> {"ok":true,"venue":"Bar name","week":"2026-11-30","until":"<ISO>"} or {"ok":false}
 *   GET  /admin                                  (the founder: the bars and this week's / next week's codes; password on the page)
 *   POST /admin  add=<name> | toggle=<id>
 */
const ABC = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
const HOUR = 3600e3;

/** the Monday (YYYY-MM-DD) of the bar week that time t is in */
export function weekOf(t) {
  const d = new Date(t - 12 * HOUR);                     // Mexico 06:00 = 12:00 UTC: shift so the day starts there
  d.setUTCDate(d.getUTCDate() - (d.getUTCDay() + 6) % 7);
  return d.toISOString().slice(0, 10);
}
export function weekEnd(week) { return new Date(Date.parse(week + "T12:00:00Z") + 7 * 24 * HOUR).toISOString(); }
export function nextWeek(week) { return new Date(Date.parse(week + "T12:00:00Z") + 7 * 24 * HOUR).toISOString().slice(0, 10); }

export async function codeFor(key, id, week) {
  const k = await crypto.subtle.importKey("raw", new TextEncoder().encode(key), { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
  const mac = new Uint8Array(await crypto.subtle.sign("HMAC", k, new TextEncoder().encode(`${id}|${week}`)));
  let s = ""; for (let i = 0; i < 8; i++) s += ABC[mac[i] % 32];
  return s;
}

const json = (o, status = 200) => new Response(JSON.stringify(o), { status, headers: { "content-type": "application/json", "access-control-allow-origin": "*", "cache-control": "no-store" } });
const tries = new Map();                                  // wrong codes per caller, per minute (one server copy; enough for a lab)

async function venues(env) { return JSON.parse((await env.VENUES.get("venues")) || "[]"); }

async function check(req, env) {
  const u = new URL(req.url), ip = req.headers.get("cf-connecting-ip") || "?", now = Date.now();
  const t = (tries.get(ip) || []).filter(x => now - x < 60e3); tries.set(ip, t);
  if (t.length >= 10) return json({ ok: false, wait: true }, 429);
  const code = (u.searchParams.get("code") || "").toUpperCase().replace(/\s/g, "");
  const week = u.searchParams.get("week") || weekOf(now);
  if (!/^\d{4}-\d{2}-\d{2}$/.test(week) || (week !== weekOf(now) && week !== nextWeek(weekOf(now)))) return json({ ok: false, why: "week" });
  for (const v of await venues(env)) {
    if (v.active && (await codeFor(env.KITHE_KEY, v.id, week)) === code) return json({ ok: true, venue: v.name, week, until: weekEnd(week) });
  }
  t.push(now); return json({ ok: false });
}

const esc = s => String(s).replace(/[&<>"]/g, c => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;" }[c]));
/** the bars page: a password field on the page (Chrome's own pop-up box got in the way), then a signed cookie for 12 hours */
async function token(env, exp) { return exp + "." + (await codeFor(env.KITHE_KEY, "admin-session", String(exp))); }
async function authed(req, env) {
  const m = /(?:^|;\s*)kithe=([^;]+)/.exec(req.headers.get("cookie") || ""); if (!m) return false;
  const [exp] = m[1].split("."); return Number(exp) > Date.now() && m[1] === await token(env, exp);
}
const page = (title, body) => new Response(`<!doctype html><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>${title}</title>
<style>body{font:16px/1.5 system-ui,sans-serif;background:#14110F;color:#FFF6E5;margin:0;padding:24px}h1{font-size:20px;margin:0 0 4px}p{color:#cbbfa8;margin:0 0 16px}
table{border-collapse:collapse;width:100%;max-width:720px}td,th{padding:10px 8px;border-bottom:1px solid #2a2420;text-align:left}th{color:#FBBE36;font-size:13px;text-transform:uppercase;letter-spacing:.06em}
.c{font:700 20px/1 ui-monospace,monospace;letter-spacing:.12em;color:#FFE16A}.off td{opacity:.45}button{font:inherit;padding:8px 14px;border:0;background:#FFF6E5;color:#14110F;cursor:pointer}
form.add{display:flex;gap:12px;margin-top:20px;max-width:720px}input{flex:1;font:inherit;padding:8px 10px;border:0}.bad{color:#F2662A}</style>${body}`,
  { headers: { "content-type": "text/html; charset=utf-8", "cache-control": "no-store" } });
const loginPage = bad => page("Kithe venue codes", `<h1>Kithe venue codes</h1><p>${bad ? '<span class="bad">That password is not right.</span> ' : ""}Type your bars-page password.</p>
<form class="add" method="post" action="/admin/login"><input type="password" name="pass" autocomplete="current-password" autofocus placeholder="Password"><button>Open</button></form>`);

async function admin(req, env) {
  const p = new URL(req.url).pathname;
  if (p === "/admin/login" && req.method === "POST") {
    const f = await req.formData(); const wrong = (tries.get("admin") || []).filter(x => Date.now() - x < 60e3);
    if (wrong.length >= 5 || !env.ADMIN_PASS || String(f.get("pass") || "") !== env.ADMIN_PASS) { wrong.push(Date.now()); tries.set("admin", wrong); return loginPage(true); }
    const tk = await token(env, Date.now() + 12 * HOUR);
    return new Response(null, { status: 303, headers: { location: "/admin", "set-cookie": `kithe=${tk}; Path=/admin; Max-Age=43200; HttpOnly; Secure; SameSite=Strict` } });
  }
  if (!(await authed(req, env))) return loginPage(false);
  let list = await venues(env);
  if (req.method === "POST") {
    const f = await req.formData();
    if (f.get("add")) { const name = String(f.get("add")).trim().slice(0, 60); if (name) list.push({ id: crypto.randomUUID().slice(0, 8), name, active: true }); }
    if (f.get("toggle")) list = list.map(v => v.id === f.get("toggle") ? { ...v, active: !v.active } : v);
    await env.VENUES.put("venues", JSON.stringify(list));
    return Response.redirect(new URL("/admin", req.url).toString(), 303);
  }
  const w = weekOf(Date.now()), nw = nextWeek(w);
  const rows = await Promise.all(list.map(async v => `<tr class="${v.active ? "" : "off"}"><td>${esc(v.name)}</td>
    <td class="c">${v.active ? await codeFor(env.KITHE_KEY, v.id, w) : "—"}</td><td class="c">${v.active ? await codeFor(env.KITHE_KEY, v.id, nw) : "—"}</td>
    <td><form method="post"><button name="toggle" value="${v.id}">${v.active ? "Switch off" : "Switch on"}</button></form></td></tr>`));
  return page("Kithe venue codes", `<h1>Kithe venue codes</h1><p>Each bar's code for this week (from Monday ${w}, 06:00) and next week (from ${nw}). Send each bar its code; it runs out Monday 06:00.</p>
<table><tr><th>Bar</th><th>This week</th><th>Next week</th><th></th></tr>${rows.join("") || '<tr><td colspan="4">No bars yet.</td></tr>'}</table>
<form class="add" method="post"><input name="add" placeholder="New bar's name" maxlength="60"><button>Add bar</button></form>`);
}

export default {
  async fetch(req, env) {
    const p = new URL(req.url).pathname;
    if (req.method === "OPTIONS") return new Response(null, { headers: { "access-control-allow-origin": "*", "access-control-allow-methods": "GET" } });
    if (p === "/check") return check(req, env);
    if (p === "/admin" || p === "/admin/login") return admin(req, env);
    return new Response("Kithe", { status: 404 });
  },
};
