// Golden test for the phone engine (engine/phone.js). Run: node tests/gas/phone-test.js
// 1. The same fixture goes through Code.gs the normal way (tests/gas mocks, Intl time zones) and through the
//    phone engine (offset tables, like the app builds from java.time). Every tab must match exactly.
// 2. The change plan: nothing after a commit, only the changed rows after an edit, clears when a tab shrinks.
// 3. Writes tests/fixtures/golden-*.json, which the app's JVM test runs through real QuickJS.
"use strict";
const assert = require("assert");
const fs = require("fs");
const path = require("path");
const vm = require("vm");
const { makeEnv, zoneOffsetMs } = require("./mocks");

const ROOT = path.join(__dirname, "..", "..");
const FIXTURES = path.join(ROOT, "tests", "fixtures");
const results = [];
function test(name, fn) {
  try {
    fn();
    results.push(true);
    console.log(`PASS  ${name}`);
  } catch (e) {
    results.push(false);
    console.log(`FAIL  ${name}\n      ${String(e && e.stack ? e.stack : e).split("\n").slice(0, 8).join("\n      ")}`);
  }
}

/* ---------- engine in a vm, loaded exactly like the app loads it ---------- */
function engineSource() {
  return [
    fs.readFileSync(path.join(ROOT, "engine", "sheet-mock.js"), "utf8"),
    fs.readFileSync(path.join(ROOT, "google-apps-script", "Code.gs"), "utf8"),
    fs.readFileSync(path.join(ROOT, "engine", "phone.js"), "utf8"),
  ].join("\n;\n");
}
function makeEngine() {
  let input = "";
  const ctx = { hesInput: () => input };
  ctx.globalThis = ctx;
  vm.createContext(ctx);
  vm.runInContext(engineSource(), ctx, { filename: "engine.js" });
  return {
    call(fn, arg) {
      input = arg === undefined ? "" : typeof arg === "string" ? arg : JSON.stringify(arg);
      return vm.runInContext(fn + "()", ctx);
    },
    json(fn, arg) {
      return JSON.parse(this.call(fn, arg));
    },
  };
}

/** Offset table for one zone, found with Intl (the app builds the same thing from java.time ZoneRules). */
function zoneTable(tz, fromMs, toMs) {
  const off = (ms) => Math.round(zoneOffsetMs(ms, tz) / 60000);
  const table = { base: off(fromMs), starts: [], offsets: [] };
  const STEP = 6 * 3600000;
  let prev = table.base;
  for (let t = fromMs + STEP; t <= toMs; t += STEP) {
    const o = off(t);
    if (o === prev) continue;
    let lo = t - STEP, hi = t; // offset changes in (lo, hi]
    while (hi - lo > 1000) {
      const mid = Math.floor((lo + hi) / 2 / 1000) * 1000;
      if (off(mid) === prev) lo = mid; else hi = mid;
    }
    table.starts.push(hi);
    table.offsets.push(o);
    prev = o;
  }
  return table;
}

/* ---------- deterministic fixture (fixed dates, not relative to today) ---------- */
const DAY = 86400000;
const BUCKET = 600000;
function isoAt(ms, offMin) {
  const local = new Date(ms + offMin * 60000).toISOString().slice(0, 19);
  if (offMin === 0) return local + "Z";
  const a = Math.abs(offMin);
  return local + (offMin < 0 ? "-" : "+") + String(Math.floor(a / 60)).padStart(2, "0") + ":" + String(a % 60).padStart(2, "0");
}
const localDate = (ms, offMin) => new Date(ms + offMin * 60000).toISOString().slice(0, 10);

/** Rows like the app sends, for `days` days ending the day before nowMs, from two apps. */
function fixtureRows(tz, nowMs, days) {
  const rows = [];
  const offAt = (ms) => Math.round(zoneOffsetMs(ms, tz) / 60000);
  const watch = "com.xiaomi.wearable";
  const phone = "com.google.android.apps.fitness";
  // local midnight of the day before "now"
  const nowOff = offAt(nowMs);
  const todayMid = Math.floor((nowMs + nowOff * 60000) / DAY) * DAY - nowOff * 60000;
  for (let d = days; d >= 1; d--) {
    const mid = todayMid - d * DAY;
    const o = offAt(mid + 12 * 3600000);
    const dayMid = Math.floor((mid + 12 * 3600000 + o * 60000) / DAY) * DAY - o * 60000;
    // heart rate buckets every 10 min, a quiet night and a busy afternoon
    for (let b = 0; b < 144; b++) {
      const s = dayMid + b * BUCKET;
      const so = offAt(s);
      const v = 58 + (b % 12) + (b > 80 && b < 100 ? 40 : 0) + (d % 5);
      rows.push({ id: `hr|600|${Math.floor(s / BUCKET)}|${watch}`, category: "Vitals", date: localDate(s, so), startTime: isoAt(s, so), endTime: isoAt(s + BUCKET, so), metric: "HeartRate", value: v, unit: "bpm", details: `min=${v - 6}; max=${v + 9}; n=10`, source: watch });
    }
    // hourly steps from both apps (the watch is more complete)
    for (let h = 7; h < 22; h++) {
      const s = dayMid + h * 3600000;
      const so = offAt(s);
      const steps = 300 + ((h * 37 + d * 11) % 500);
      for (const [src, f] of [[watch, 1], [phone, 0.6]]) {
        rows.push({ id: `act|Steps|${localDate(s, so)}|h${h}|${src}`, category: "Activity", date: localDate(s, so), startTime: isoAt(s, so), endTime: isoAt(s + 3600000, so), metric: "Steps", value: Math.round(steps * f), unit: "count", details: "", source: src });
      }
      rows.push({ id: `act|ActiveCalories|${localDate(s, so)}|h${h}|${watch}`, category: "Activity", date: localDate(s, so), startTime: isoAt(s, so), endTime: isoAt(s + 3600000, so), metric: "ActiveCalories", value: 20 + (h % 7) * 3, unit: "kcal", details: "", source: watch });
    }
    // sleep the night before: 23:10 to 06:40 local, with stages
    const sS = dayMid - 50 * 60000, sE = dayMid + 400 * 60000;
    rows.push({ id: `sleep|${sS}|${watch}`, category: "Sleep", date: localDate(sE, offAt(sE)), startTime: isoAt(sS, offAt(sS)), endTime: isoAt(sE, offAt(sE)), metric: "SleepSession", value: Math.round((sE - sS) / 60000), unit: "min", details: "deep=80; light=250; rem=90; awake=30", source: watch });
    // resting HR, weight every 3 days, a workout every other day
    rows.push({ id: `rhr|${dayMid}|${watch}`, category: "Vitals", date: localDate(dayMid + 8 * 3600000, o), startTime: isoAt(dayMid + 8 * 3600000, o), endTime: "", metric: "RestingHeartRate", value: 55 + (d % 4), unit: "bpm", details: "", source: watch });
    if (d % 3 === 0) rows.push({ id: `wt|${dayMid}|${phone}`, category: "BodyMeasurements", date: localDate(dayMid + 7 * 3600000, o), startTime: isoAt(dayMid + 7 * 3600000, o), endTime: "", metric: "Weight", value: 72.4 - d * 0.05, unit: "kg", details: "", source: phone });
    if (d % 2 === 0) {
      const wS = dayMid + 17 * 3600000, wE = wS + 45 * 60000;
      rows.push({ id: `ex|${wS}|${watch}`, category: "Activity", date: localDate(wS, o), startTime: isoAt(wS, o), endTime: isoAt(wE, o), metric: "ExerciseSession", value: 45, unit: "min", details: "type=RUNNING; title=Evening run", source: watch });
    }
  }
  return rows;
}

function scenario(tz, nowIso, days) {
  const nowMs = Date.parse(nowIso);
  return { tz, nowMs, rows: fixtureRows(tz, nowMs, days) };
}

/** Code.gs the normal way: tabs after one POST (which rebuilds). */
function viaScript(sc) {
  const env = makeEnv({ tz: sc.tz, nowMs: sc.nowMs });
  env.ss.deleteSheet(env.ss.getSheetByName("Sheet1")); // the app creates its spreadsheet without it
  env.eval("getToken_(true)");
  const secret = env.props.SECRET_TOKEN;
  const res = env.post({ secret, tz: sc.tz, rows: sc.rows, finalize: false });
  assert.ok(res.ok, JSON.stringify(res));
  env.eval("rebuildAll(SpreadsheetApp.getActiveSpreadsheet())"); // one rebuild, like the phone's finalize
  const tabs = {};
  for (const sh of env.ss.getSheets()) {
    const width = Math.max(1, sh.getLastColumn());
    tabs[sh.name] = sh.rows.map((r) => {
      const o = [];
      for (let j = 0; j < width; j++) {
        let v = r[j];
        if (v === undefined || v === null) v = "";
        if (typeof v === "string" && v.charAt(0) === "'") v = v.slice(1);
        if (typeof v === "number" && !isFinite(v)) v = "";
        o.push(v);
      }
      return o;
    });
  }
  return tabs;
}

function phoneInput(sc) {
  return { tz: sc.tz, nowMs: sc.nowMs, zones: { [sc.tz]: zoneTable(sc.tz, sc.nowMs - 400 * DAY, sc.nowMs + 400 * DAY) }, state: null, sheetTabs: {} };
}

/** Same data through the phone engine. */
function viaPhone(sc) {
  const eng = makeEngine();
  eng.json("hesOpen", phoneInput(sc));
  const ing = eng.json("hesIngest", { tz: sc.tz, rows: sc.rows });
  assert.ok(ing.ok, JSON.stringify(ing));
  eng.json("hesFinalize");
  return { eng, tabs: eng.json("hesAllTabs") };
}

function sameTabs(a, b, label) {
  const names = Object.keys(a).sort();
  assert.deepStrictEqual(Object.keys(b).sort(), names, label + ": tab names differ");
  for (const n of names) {
    assert.strictEqual(b[n].length, a[n].length, `${label}: ${n} row count ${b[n].length} vs ${a[n].length}`);
    for (let i = 0; i < a[n].length; i++) assert.deepStrictEqual(b[n][i], a[n][i], `${label}: ${n} row ${i + 1} differs`);
  }
}

const SCENARIOS = {
  dhaka: scenario("Asia/Dhaka", "2026-03-15T06:30:00Z", 21),
  newyork: scenario("America/New_York", "2026-03-20T16:00:00Z", 21), // crosses the 8 March DST change
};

for (const [label, sc] of Object.entries(SCENARIOS)) {
  test(`${label}: phone engine tabs match Code.gs exactly`, () => {
    const script = viaScript(sc);
    const phone = viaPhone(sc).tabs;
    assert.ok(script.Daily_Summary.length > 15, "fixture produced too few days");
    sameTabs(script, phone, label);
  });
}

test("plan: a fresh engine sends every row; after commit nothing; one edit sends one row", () => {
  const sc = SCENARIOS.dhaka;
  const { eng } = viaPhone(sc);
  let plan = eng.json("hesPlan");
  const tabNames = plan.tabs.map((t) => t.name);
  assert.ok(tabNames.indexOf("START_HERE_for_AI") === 0, "output tabs first: " + tabNames.join(","));
  assert.ok(plan.tabs.every((t) => t.isNew));
  const all = eng.json("hesAllTabs");
  const sentRows = plan.updates.reduce((n, u) => n + u.values.length, 0);
  const totalRows = Object.values(all).reduce((n, rows) => n + rows.length, 0);
  assert.strictEqual(sentRows, totalRows);
  eng.call("hesCommit");
  plan = eng.json("hesPlan");
  assert.strictEqual(plan.updates.length, 0, "nothing changed after commit");
  assert.strictEqual(plan.clears.length, 0);
  // change one step value: one raw row, then the rebuild changes some summary rows
  const steps = sc.rows.find((r) => r.metric === "Steps");
  const ing = eng.json("hesIngest", { tz: sc.tz, rows: [Object.assign({}, steps, { value: steps.value + 1000 })] });
  assert.strictEqual(ing.updated, 1);
  plan = eng.json("hesPlan");
  const act = plan.updates.filter((u) => u.tab === "Activity");
  assert.strictEqual(act.length, 1);
  assert.strictEqual(act[0].values.length, 1);
  assert.strictEqual(act[0].values[0][5], steps.value + 1000);
  eng.call("hesCommit");
});

test("plan: shrinking tab is cleared; apostrophes never reach the sheet; state round-trips", () => {
  const sc = SCENARIOS.dhaka;
  const { eng } = viaPhone(sc);
  eng.call("hesCommit");
  const state = eng.call("hesState");
  // reopen from saved state, with the user's own My_Notes and Events as read from the sheet
  const eng2 = makeEngine();
  const notes = [["Key", "Value", "What to write"], ["Age", "41", ""], ["Main_goal", "=sleep better", ""]];
  const events = [["Date", "End_Date", "Type", "Description"], ["2026-03-05", "2026-03-07", "Illness", "flu"]];
  eng2.json("hesOpen", Object.assign(phoneInput(sc), { state: JSON.parse(state), sheetTabs: { My_Notes: notes, Events: events } }));
  let plan = eng2.json("hesPlan");
  assert.strictEqual(plan.updates.length, 0, "reopened state equals what was pushed: " + JSON.stringify(plan.updates.slice(0, 2)));
  eng2.json("hesFinalize");
  plan = eng2.json("hesPlan");
  const tabs = eng2.json("hesAllTabs");
  const daily = tabs.Daily_Summary;
  const evCol = daily[0].indexOf("Events");
  assert.ok(evCol > 0, "Daily_Summary has an Events column");
  assert.ok(daily.some((r) => String(r[evCol]).indexOf("flu") >= 0), "event from the sheet reached the summary");
  assert.ok(!plan.updates.some((u) => u.tab === "My_Notes" || u.tab === "Events"), "user tabs untouched");
  for (const u of plan.updates) for (const r of u.values) for (const v of r) {
    assert.ok(!(typeof v === "string" && v.charAt(0) === "'"), "apostrophe in " + u.tab + ": " + v);
  }
  // a missing user tab is recreated from the template
  const eng3 = makeEngine();
  eng3.json("hesOpen", Object.assign(phoneInput(sc), { state: JSON.parse(state), sheetTabs: { Events: null } }));
  plan = eng3.json("hesPlan");
  const ev = plan.tabs.find((t) => t.name === "Events");
  assert.ok(ev && ev.isNew, "Events recreated as a new tab");
  // a tab that got shorter is cleared below its new end
  eng3.call("hesCommit");
  eng3.call("hesInput"); // no-op
  vmShrink(eng3);
  plan = eng3.json("hesPlan");
  const c = plan.clears.find((x) => x.tab === "Insights");
  assert.ok(c && c.from >= 2, "Insights cleared below new end: " + JSON.stringify(plan.clears));
});

/** Empties the Insights tab except its header, via the engine's own globals. */
function vmShrink(eng) {
  eng.call("(function(){ const sh = SpreadsheetApp.getActiveSpreadsheet().getSheetByName('Insights'); sh.rows = sh.rows.slice(0, 1); return ''; })");
}

/* ---------- optional: a big fixture for timing the phone engine (HES_PERF_DAYS=365) ---------- */
if (process.env.HES_PERF_DAYS) {
  const sc = scenario("Asia/Dhaka", "2026-12-15T06:30:00Z", Number(process.env.HES_PERF_DAYS));
  const input = phoneInput(sc);
  delete input.zones;
  const t0 = Date.now();
  viaPhone(sc);
  console.log(`perf: ${sc.rows.length} rows through the engine in Node: ${Date.now() - t0} ms`);
  fs.mkdirSync(path.join(ROOT, "runs"), { recursive: true });
  fs.writeFileSync(path.join(ROOT, "runs", "perf-fixture.json"), JSON.stringify({ input, payload: { tz: sc.tz, rows: sc.rows } }));
}

/* ---------- golden files for the JVM (QuickJS) test ---------- */
const failed = results.filter((r) => !r).length;
if (!failed) {
  fs.mkdirSync(FIXTURES, { recursive: true });
  for (const [label, sc] of Object.entries(SCENARIOS)) {
    const input = phoneInput(sc);
    delete input.zones; // the JVM test builds the table from java.time, which is part of what it checks
    const golden = { input, payload: { tz: sc.tz, rows: sc.rows }, tabs: viaScript(sc) };
    fs.writeFileSync(path.join(FIXTURES, `golden-${label}.json`), JSON.stringify(golden));
  }
  console.log("wrote tests/fixtures/golden-*.json");
}
console.log(`\n${results.length - failed} passed, ${failed} failed`);
process.exit(failed ? 1 : 0);
