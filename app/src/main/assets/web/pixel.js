/* Pixel dissolve: covers an element with square pixels that vanish in a shuffled order (a reveal), or appear (a hide).
   Used for occasional changes only (a new match, the winners, a sheet opening), never for frequent ones. */
(function () {
  const reduce = matchMedia("(prefers-reduced-motion: reduce)").matches;
  function cells(el, size, color) {
    const r = el.getBoundingClientRect();
    const cols = Math.max(1, Math.ceil(r.width / size)), rows = Math.max(1, Math.ceil(r.height / size));
    const d = document.createElement("div"); d.className = "dissolve";
    d.style.gridTemplateColumns = `repeat(${cols}, 1fr)`; d.style.gridTemplateRows = `repeat(${rows}, 1fr)`;
    const list = [];
    for (let i = 0; i < cols * rows; i++) { const c = document.createElement("i"); if (color) c.style.background = color; d.appendChild(c); list.push(c); }
    if (getComputedStyle(el).position === "static") el.style.position = "relative";
    el.appendChild(d);
    for (let i = list.length - 1; i > 0; i--) { const j = Math.floor(Math.random() * (i + 1)); [list[i], list[j]] = [list[j], list[i]]; }
    return { d, list };
  }
  /** reveal [el] through vanishing pixels over [ms] (default 260) */
  function reveal(el, opts) {
    opts = opts || {};
    if (reduce) { el.animate([{ opacity: 0 }, { opacity: 1 }], { duration: 180, easing: "ease-out" }); return; }
    const { d, list } = cells(el, opts.size || 16, opts.color);
    const ms = opts.ms || 260, per = ms / list.length;
    requestAnimationFrame(() => list.forEach((c, i) => setTimeout(() => (c.style.opacity = 0), i * per)));
    setTimeout(() => d.remove(), ms + 120);
  }
  window.Pixel = { reveal };
})();
