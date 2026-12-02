// Lineup checks (run in CI and on the computer: node lineup.test.js)
const L = require("./lineup.js");
let fails = 0;
const ok = (c, m) => { if (!c) { fails++; console.log("FAIL", m); } else console.log("ok  ", m); };
function night() {
  return { games: [L.newGame("marb", "Marblation", 4), L.newGame("rumb", "Rumble", 2), L.newGame("cas", "Classic Casino", 4), L.newGame("hunt", "The Hunt", 4)] };
}
const add = (n, id, k) => { for (let i = 0; i < k; i++) L.join(n, id, id + i, 1000 + i); };

// 1 · the least wanted goes first, the most wanted is the big finale
let n = night(); add(n, "marb", 9); add(n, "rumb", 3); add(n, "cas", 2); add(n, "hunt", 1);
let order = L.ranked(n).map(g => g.id);
ok(JSON.stringify(order) === JSON.stringify(["cas", "rumb", "marb"]), "order by players, The Hunt (1 player) left out: " + order);
let s = L.next(n); ok(s.game === "cas" && s.final, "Classic Casino (2 players, no qualifiers) plays first, as its final");

// 2 · play the whole night as it happens; the finale is last and Marblation's matches spread out
const played = [];
while ((s = L.next(n))) { played.push(s.game + (s.final ? "F" : "q")); L.finish(n, s.game, { winners: ["x"] }); }
ok(played[played.length - 1] === "marbF", "the night ends with Marblation's final: " + played.join(" "));
ok(played.filter(p => p === "marbq").length === 3, "Marblation 9 players / 4 per match = 3 qualifiers");
ok(played.indexOf("rumbF") < played.indexOf("marbF") && played.indexOf("casF") === 0, "finals in lineup order");
ok(played.indexOf("marbq") < played.indexOf("rumbF"), "Marblation's qualifiers start before Rumble's final (spread through the night)");

// 3 · late joiners: a game climbs and gets more rounds
n = night(); add(n, "marb", 5); add(n, "rumb", 3);
ok(L.ranked(n).map(g => g.id).join() === "rumb,marb", "Rumble before Marblation");
const chs = []; for (let i = 0; i < 4; i++) chs.push(L.join(n, "rumb", "late" + i, 5000 + i));
ok(chs.map(c => c.climbed).join() === "false,false,true,false" && chs[2].isFinale && !chs[1].climbed, "a tie (5 and 5) keeps Marblation on top; the 6th Rumble player lifts Rumble into the finale");
ok(chs.map(c => c.moreRounds).join() === "0,1,0,1", "more rounds are announced only when the players need another match");
ok(L.ranked(n).map(g => g.id).join() === "marb,rumb", "Rumble (7) climbs above Marblation (5): it is now the finale");
ok(L.quals(L.ranked(n)[1]) === 4, "Rumble 7 players / 2 per match = 4 qualifiers");
ok(L.join(n, "rumb", "late0") === null, "the same player twice counts once");

// 4 · counted as it happens: a finished final stays finished, the rest adapts
n = night(); add(n, "cas", 2); add(n, "rumb", 3);
s = L.next(n); L.finish(n, s.game, null);
ok(L.next(n).game === "rumb", "after Classic Casino's final, Rumble");
add(n, "cas", 6);
ok(L.next(n).game === "rumb", "Classic Casino is already done tonight even if more join");

// 5 · the banner's "next" never changes the real night
n = night(); add(n, "cas", 2); add(n, "marb", 5);
const cur = L.next(n), nx = L.after(n, cur);
ok(cur.game === "cas" && nx && nx.game === "marb", "after() shows what comes next");
ok(L.next(n).game === "cas", "after() did not change the night");

if (fails) { console.log(fails + " failed"); process.exit(1); } else console.log("all lineup checks passed");
