const { d3, topojson } = window;
const $ = (selector) => document.querySelector(selector);
const calm = matchMedia("(prefers-reduced-motion: reduce)").matches;
const whole = d3.format(",.0f");
const signed = (tone) => d3.format("+.2f")(Math.abs(tone) < 0.005 ? 0 : tone); // never "-0.00"
const languages = new Intl.DisplayNames(["en"], { type: "language" });

let atlas, stories, land;
let chosen = null; // ISO3 code of the selected country
let span = null; // [first, last] bucket, or null for the whole period
let view = "globe";
let shown = 12;
let timer = null;

const date = (stamp) => new Date(stamp + "Z");
const day = d3.utcFormat("%-d %b");
const json = (name) => fetch(`data/${name}.json`).then((r) => (r.ok ? r.json() : Promise.reject(new Error(`${name}: ${r.status}`))));
const bounds = () => span ?? [0, atlas.buckets.length - 1];
const attention = (country) => d3.sum(country.foreign.slice(bounds()[0], bounds()[1] + 1));
const byCode = (code) => atlas.countries.find((c) => c.iso3 === code);
const languageName = (code) => { try { return languages.of(code); } catch { return code; } };
// Few reports make an unsteady average, so thinly covered countries keep the plain land colour.
const toneKnown = (country) => country?.tone != null && country.scoredReports >= 30;

function element(tag, props = {}, ...children) {
  const node = Object.assign(document.createElement(tag), props);
  node.append(...children.filter((child) => child != null));
  return node;
}

function tip(event, text) {
  const box = $("#tip");
  box.hidden = !text;
  if (!text) return;
  box.textContent = text;
  box.style.left = Math.min(event.clientX + 14, innerWidth - 270) + "px";
  box.style.top = event.clientY + 14 + "px";
}

// --- Map ---------------------------------------------------------------------------------------------------------

const world = d3.select("#world");
const globe = d3.geoOrthographic().rotate([-55, -22]).clipAngle(90);
const flat = d3.geoNaturalEarth1();
let toneColour;

function readInks() {
  const ink = (name) => getComputedStyle(document.documentElement).getPropertyValue(name).trim();
  const known = atlas.countries.filter(toneKnown);
  const middle = d3.median(known, (c) => c.tone);
  const reach = d3.quantile(known.map((c) => Math.abs(c.tone - middle)).sort(d3.ascending), 0.95) || 1;
  toneColour = d3.scaleLinear([middle - reach, middle, middle + reach], [ink("--low"), ink("--mid"), ink("--high")]).interpolate(d3.interpolateLab).clamp(true);
}

function drawMap() {
  const { width, height } = $("#world").getBoundingClientRect();
  const projection = view === "globe" ? globe : flat;
  projection.fitExtent([[6, 10], [width - 6, height - 10]], { type: "Sphere" });
  const path = d3.geoPath(projection);
  const radius = d3.scaleSqrt([0, d3.max(atlas.countries, (c) => attention(c)) || 1], [0, Math.min(width, height) / 11]);
  const rotation = globe.rotate();
  const centre = [-rotation[0], -rotation[1]];
  const visible = atlas.countries
    .map((country) => ({ country, r: radius(attention(country)), at: projection([country.lon, country.lat]) }))
    .filter((b) => b.r > 0.8 && b.at && (view === "flat" || d3.geoDistance(centre, [b.country.lon, b.country.lat]) < 1.5));

  world.selectAll(".sea").data([{ type: "Sphere" }]).join("path").attr("class", "sea").attr("d", path);
  world.selectAll(".graticule").data([d3.geoGraticule10()]).join("path").attr("class", "graticule").attr("d", path);
  world.selectAll(".country").data(land).join("path")
    .attr("class", (f) => "country" + (f.country && f.country.iso3 === chosen ? " selected" : ""))
    .attr("d", path)
    .attr("fill", (f) => (toneKnown(f.country) ? toneColour(f.country.tone) : "var(--land)"))
    .on("click", (event, f) => f.country && choose(f.country.iso3))
    .on("pointermove", (event, f) => tip(event, f.country
      ? `${f.country.name}: ${whole(attention(f.country))} reports from abroad${toneKnown(f.country) ? `, tone ${signed(f.country.tone)}` : ""}`
      : `${f.properties.name}: no coverage`))
    .on("pointerleave", (event) => tip(event, null));
  world.selectAll(".bubble").data(visible, (b) => b.country.iso3).join("circle").attr("class", "bubble")
    .attr("cx", (b) => b.at[0]).attr("cy", (b) => b.at[1]).attr("r", (b) => b.r);
}

world.call(d3.drag().on("drag", (event) => {
  if (view !== "globe") return;
  const [x, y] = globe.rotate();
  const speed = 60 / globe.scale();
  globe.rotate([x + event.dx * speed, Math.max(-80, Math.min(80, y - event.dy * speed))]);
  drawMap();
}));

function turnTo(country) {
  if (view !== "globe") return;
  const turn = d3.interpolate(globe.rotate(), [-country.lon, -country.lat * 0.8]);
  if (calm) globe.rotate(turn(1));
  else d3.transition().duration(700).tween("turn", () => (t) => { globe.rotate(turn(t)); drawMap(); });
}

// --- Time --------------------------------------------------------------------------------------------------------

function drawTime() {
  const svg = d3.select("#time");
  const { width, height } = $("#time").getBoundingClientRect();
  const margin = { left: 44, right: 10, top: 26, bottom: 22 };
  const country = chosen && byCode(chosen);
  const values = country ? country.foreign : atlas.buckets.map((_, i) => d3.sum(atlas.countries, (c) => c.foreign[i]));
  const times = atlas.buckets.map(date);
  const x = d3.scaleUtc(d3.extent(times), [margin.left, width - margin.right]);
  const y = d3.scaleLinear([0, d3.max(values) || 1], [height - margin.bottom, margin.top]).nice(3);
  svg.selectAll("*").remove();
  svg.append("text").attr("x", 2).attr("y", 12).attr("class", "meta").attr("fill", "currentColor")
    .text(`${country ? country.name : "All countries"}: reports from abroad, every ${atlas.coverage.bucketHours} h`);
  svg.append("g").attr("class", "axis").attr("transform", `translate(0,${height - margin.bottom})`)
    .call(d3.axisBottom(x).ticks(Math.min(width / 80, 14)).tickFormat(times.at(-1) - times[0] > 2 * 864e5 ? day : d3.utcFormat("%H:%M")).tickSizeOuter(0));
  svg.append("g").attr("class", "axis").attr("transform", `translate(${margin.left},0)`).call(d3.axisLeft(y).ticks(3, "~s")).select(".domain").remove();
  svg.append("path").attr("class", "area").attr("d", d3.area((_, i) => x(times[i]), y(0), (v) => y(v))(values));
  svg.append("path").attr("class", "line").attr("d", d3.line((_, i) => x(times[i]), (v) => y(v))(values));
  if (span) svg.append("rect").attr("class", "selection").attr("x", x(times[span[0]])).attr("width", Math.max(2, x(times[span[1]]) - x(times[span[0]]))).attr("y", margin.top).attr("height", height - margin.top - margin.bottom);
  const nearest = (px) => d3.bisectCenter(times, x.invert(px));
  let start = null;
  svg.on("pointerdown", (event) => { stop(); start = nearest(d3.pointer(event)[0]); svg.node().setPointerCapture(event.pointerId); })
    .on("pointermove", (event) => {
      const i = nearest(d3.pointer(event)[0]);
      tip(event, `${d3.utcFormat("%-d %b, %H:%M")(times[i])} UTC: ${whole(values[i])} reports`);
      if (start !== null && i !== start) { span = d3.extent([start, i]); drawMap(); drawRange(); }
    })
    .on("pointerup", () => { if (start !== null) { start = null; render(); } })
    .on("pointerleave", (event) => tip(event, null));
}

function drawRange() {
  const [first, last] = bounds().map((i) => date(atlas.buckets[i]));
  $("#range").textContent = day(first) === day(last) ? day(first) : `${day(first)} to ${day(last)}`;
}

function stop() {
  clearInterval(timer);
  timer = null;
  $("#play").setAttribute("aria-pressed", "false");
}

$("#play").onclick = () => {
  if (timer) return stop();
  const width = Math.max(1, Math.round(24 / atlas.coverage.bucketHours));
  let at = 0;
  const step = () => {
    if (at >= atlas.buckets.length) return stop();
    span = [at, Math.min(at + width, atlas.buckets.length) - 1];
    at += width;
    render();
  };
  $("#play").setAttribute("aria-pressed", "true");
  timer = setInterval(step, 1100);
  step();
};
$("#reset").onclick = () => { stop(); span = null; render(); };
for (const button of document.querySelectorAll("[data-view]")) button.onclick = () => {
  view = button.dataset.view;
  document.querySelectorAll("[data-view]").forEach((b) => b.setAttribute("aria-pressed", b === button));
  drawMap();
};

// --- Panel -------------------------------------------------------------------------------------------------------

function drawPanel() {
  const panel = $("#panel");
  const country = chosen && byCode(chosen);
  if (country) {
    const enough = toneKnown(country);
    const facts = element("dl");
    const fact = (name, value) => facts.append(element("dt", { textContent: name }), element("dd", { textContent: value }));
    fact("Reports from abroad, this period", whole(attention(country)));
    fact("Rank, this period", `${1 + d3.sum(atlas.countries, (c) => attention(c) > attention(country))} of ${atlas.countries.length}`);
    fact("Reports from its own press, all days", whole(country.domesticReports));
    if (enough) {
      fact("Tone, corrected for outlets", signed(country.tone));
      fact("95% interval", `${signed(country.toneLow)} to ${signed(country.toneHigh)}`);
      fact("Tone, plain average", signed(country.plainTone));
    }
    panel.replaceChildren(
      element("button", { textContent: "All countries", onclick: () => choose(null) }),
      element("h3", { textContent: country.name, style: "margin-top:1rem" }), facts,
      element("p", { className: "note", textContent: enough
        ? "Tone runs from -1 to +1 and covers the whole period. The corrected figure estimates what an average outlet would say, so a country is not marked down for being covered by gloomy papers."
        : "Too few scored reports for a dependable tone." }));
    return;
  }
  const rows = d3.sort(atlas.countries, (c) => -attention(c)).slice(0, 20).map((c) => element("tr", {},
    element("td", {}, element("button", { textContent: c.name, onclick: () => choose(c.iso3) })),
    element("td", { textContent: whole(attention(c)) }),
    element("td", { textContent: toneKnown(c) ? signed(c.tone) : "n/a" })));
  panel.replaceChildren(element("h2", { textContent: "Most watched from abroad" }), element("table", {},
    element("thead", {}, element("tr", {}, ...["Country", "Reports", "Tone, whole period"].map((t) => element("th", { textContent: t, scope: "col" })))),
    element("tbody", {}, ...rows)));
}

// --- Lists -------------------------------------------------------------------------------------------------------

function drawSurges() {
  const best = new Map(); // the strongest day of each country
  for (const surge of atlas.surges) if (!best.has(surge.iso3)) best.set(surge.iso3, surge);
  $("#surges").hidden = best.size === 0;
  $("#surges ol").replaceChildren(...[...best.values()].slice(0, 8).map((s) => element("li", {},
    element("b", { textContent: `${d3.format(".1f")(s.supported)}×` }),
    element("button", { textContent: byCode(s.iso3)?.name ?? s.iso3, onclick: () => {
      const inDay = d3.range(atlas.buckets.length).filter((i) => atlas.buckets[i].startsWith(s.day));
      stop();
      span = d3.extent(inDay);
      choose(s.iso3);
      $("#map").scrollIntoView({ behavior: calm ? "auto" : "smooth" });
    } }), ` on ${day(date(s.day + "T00:00"))}`,
    element("div", { className: "meta", textContent: `${whole(s.observed)} reports, ${whole(s.expected)} expected` }),
    element("div", { textContent: s.headline ?? "" }))));
}

function drawStories() {
  const [first, last] = bounds();
  const count = (s) => d3.sum(Object.entries(s.series), ([i, n]) => (+i >= first && +i <= last ? n : 0));
  const matching = stories
    .filter((s) => (!chosen || (s.countries[chosen] ?? 0) >= 0.2) && count(s) > 0)
    .sort((a, b) => (span ? count(b) - count(a) : b.outlets - a.outlets));
  $("#scope").replaceChildren(...(chosen ? [`about ${byCode(chosen).name}`] : []));
  $("#more").hidden = matching.length <= shown;
  $("#stories ol").replaceChildren(...(matching.length ? matching.slice(0, shown).map(storyItem) : [element("p", { textContent: "None of the 600 most widely carried stories match. Try a longer period." })]));
}

function storyItem(story) {
  const names = Object.keys(story.countries).slice(0, 3).map((code) => byCode(code)?.name ?? code).join(", ");
  const sources = story.sources.map((s) => element("li", {},
    element("a", { href: s.url, textContent: s.headline, rel: "noopener", target: "_blank", lang: "" }), ` ${s.outlet}, ${languageName(s.language)}`));
  const n = atlas.buckets.length;
  const x = d3.scaleLinear([0, n - 1], [1, 219]);
  const y = d3.scaleLinear([0, d3.max(Object.values(story.series))], [35, 2]);
  const spark = d3.create("svg").attr("class", "spark").attr("viewBox", "0 0 220 36").attr("aria-hidden", "true");
  spark.append("path").attr("class", "area").attr("d", d3.area((i) => x(i), y(0), (i) => y(story.series[i] ?? 0))(d3.range(n)));
  return element("li", {},
    element("div", {}, element("details", {}, element("summary", { textContent: story.headline }), element("ul", {}, ...sources)),
      element("div", { className: "meta", textContent: [`${whole(story.outlets)} outlets`, `${story.languages} language${story.languages === 1 ? "" : "s"}`, `${whole(story.reports)} independent reports`, names, story.tone == null ? null : `tone ${signed(story.tone)}`].filter(Boolean).join(" · ") })),
    spark.node());
}
$("#more").onclick = () => { shown += 20; drawStories(); };

// --- Start -------------------------------------------------------------------------------------------------------

function choose(code) {
  chosen = code;
  shown = 12;
  if (code) turnTo(byCode(code));
  render();
}

function render() {
  drawMap();
  drawTime();
  drawRange();
  drawPanel();
  drawStories();
}

async function load() {
  [atlas, stories] = await Promise.all([json("atlas"), json("stories")]);
  const codes = new Map(atlas.countries.map((c) => [c.numeric, c]));
  for (const feature of land) feature.country = codes.get(+feature.id) ?? (feature.properties.name === "Kosovo" ? byCode("XKX") : undefined);
  const c = atlas.coverage;
  $("#lead").textContent = `${whole(c.articles)} news articles in ${c.languages} languages from ${whole(c.outlets)} outlets, ${d3.utcFormat("%-d %B")(date(c.from))} to ${d3.utcFormat("%-d %B %Y")(date(c.to))}: which countries the rest of the world was writing about, in what tone, and over which stories.`;
  $("#scored").textContent = whole(c.scored);
  readInks();
  drawSurges();
  render();
}

try {
  const topology = await fetch("vendor/countries-110m.json").then((r) => r.json());
  land = topojson.feature(topology, topology.objects.countries).features;
  await load();
  new ResizeObserver(() => { drawMap(); drawTime(); }).observe($("#map"));
  matchMedia("(prefers-color-scheme: dark)").addEventListener("change", () => { readInks(); render(); });
  if (atlas.coverage.live) new EventSource("events").addEventListener("refresh", load);
} catch (error) {
  $("#lead").textContent = `The atlas could not load its data (${error.message}).`;
}
