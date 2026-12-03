/* Nightlife: THE NIGHT'S LINEUP (founder, Dec 2 2026)
 * - Players pick the games they want. Fewest players = first competition of the night; most players = THE BIG FINALE.
 * - Each game's matches are spread through the night and end in its own final, in that order.
 * - Matches are counted as they actually happen (a result arrives, or the MC marks it done), and the plan adapts:
 *   when more people join, a game climbs the lineup and gets more rounds.
 * Pure logic, no screen: runs in the console's page and in node (lineup.test.js).
 */
(function (root) {
  "use strict";
  const MIN_PLAYERS = 2;

  function newGame(id, name, perMatch, pkg) {
    return { id, name, perMatch: Math.max(2, perMatch || 4), pkg: pkg || "", players: [], qualsPlayed: 0, finalPlayed: false, results: [] };
  }

  /** qualifying matches this game needs for its players (0 = straight to the final) */
  function quals(g) { const n = g.players.length; return n > g.perMatch ? Math.ceil(n / g.perMatch) : 0; }
  function matchesTotal(g) { return g.players.length >= MIN_PLAYERS ? quals(g) + 1 : 0; }
  function matchesLeft(g) { return g.players.length < MIN_PLAYERS ? 0 : Math.max(0, quals(g) - g.qualsPlayed) + (g.finalPlayed ? 0 : 1); }
  function done(g) { return g.finalPlayed; }

  /** games in lineup order: least wanted first, most wanted last (the big finale).
   *  Ties: the game that reached that number first keeps the higher place (a tie never makes a game jump). */
  function ranked(night) {
    return night.games.filter(g => g.players.length >= MIN_PLAYERS || g.finalPlayed)
      .slice().sort((a, b) => (a.players.length - b.players.length) || ((b.lastJoin || 0) - (a.lastJoin || 0)) || a.name.localeCompare(b.name));
  }

  /** the next match to play, or null when the night is over. A finished game keeps its place.
   *  Rule: the first unfinished game in the lineup plays its final as soon as its qualifiers are done; until then,
   *  qualifiers of every unfinished game take turns (lineup order), so each game's matches spread through the night. */
  function next(night) {
    const order = ranked(night).filter(g => !done(g));
    if (!order.length) return null;
    const first = order[0];
    if (first.qualsPlayed >= quals(first)) return slot(first, true, order.length === 1);
    const withQuals = order.filter(g => g.qualsPlayed < quals(g));
    // take turns: the game whose qualifiers are least advanced (share played), lineup order breaks ties
    withQuals.sort((a, b) => (a.qualsPlayed / quals(a)) - (b.qualsPlayed / quals(b)) || order.indexOf(a) - order.indexOf(b));
    const g = withQuals[0];
    return slot(g, false, false);
  }
  function slot(g, isFinal, finale) {
    return { game: g.id, name: g.name, final: isFinal, finale: isFinal && finale,
             n: isFinal ? quals(g) + 1 : g.qualsPlayed + 1, of: quals(g) + 1,
             label: isFinal ? (finale ? "THE BIG FINALE" : "Final") : `Match ${g.qualsPlayed + 1} of ${quals(g) + 1}` };
  }
  /** the match [gameId] would play now if it started by itself, or null (finished tonight / under 2 players) */
  function slotFor(night, gameId) {
    const g = night.games.find(x => x.id === gameId);
    if (!g || done(g) || g.players.length < MIN_PLAYERS) return null;
    const order = ranked(night).filter(x => !done(x));
    return slot(g, g.qualsPlayed >= quals(g), order.length === 1 && order[0] === g);
  }
  /** the match after [cur] (for the TVs' "next" banner) */
  function after(night, cur) {
    if (!cur) return null;
    const copy = JSON.parse(JSON.stringify(night));
    finish(copy, cur.game, null);
    return next(copy);
  }

  /** a player signed up for a game (the same name twice counts once). Returns what changed, for the announcement. */
  function join(night, gameId, player, now) {
    const g = night.games.find(x => x.id === gameId); if (!g) return null;
    if (g.players.includes(player)) return null;
    const before = ranked(night).map(x => x.id), qBefore = quals(g);
    g.players.push(player);
    g.lastJoin = now || Date.now();
    const afterR = ranked(night).map(x => x.id);
    return { game: g.id, name: g.name, players: g.players.length,
             climbed: before.indexOf(g.id) >= 0 && afterR.indexOf(g.id) > before.indexOf(g.id),
             place: afterR.length - afterR.indexOf(g.id), moreRounds: quals(g) - qBefore, isFinale: afterR[afterR.length - 1] === g.id };
  }

  /** a match of this game ended (a result arrived, or the MC marked it done). Counts what actually happened. */
  function finish(night, gameId, result) {
    const g = night.games.find(x => x.id === gameId); if (!g || g.finalPlayed) return null;
    const wasFinal = g.qualsPlayed >= quals(g);
    if (wasFinal) g.finalPlayed = true; else g.qualsPlayed++;
    if (result) g.results.push(result);
    return { game: g.id, final: wasFinal };
  }

  root.Lineup = { newGame, quals, matchesTotal, matchesLeft, ranked, next, slotFor, after, join, finish, MIN_PLAYERS };
  if (typeof module !== "undefined") module.exports = root.Lineup;
})(typeof window !== "undefined" ? window : globalThis);
