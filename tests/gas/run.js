// Local tests for Code.gs. Run: node tests/gas/run.js   (simulated data only)
"use strict";
const assert = require("assert");
const { makeEnv, Utilities } = require("./mocks");

const results = [];
function test(name, fn) {
  const t0 = Date.now();
  try {
    fn();
    results.push([true, name]);
    console.log(`PASS  ${name}  (${Date.now() - t0} ms)`);
  } catch (e) {
    results.push([false, name]);
    console.log(`FAIL  ${name}\n      ${String(e && e.stack ? e.stack : e).split("\n").slice(0, 6).join("\n      ")}`);
  }
}

/* ---------------- helpers ---------------- */
const DAY = 86400000;
const BUCKET = 600000;
const PKG = "com.example.watch";

/** ISO with a fixed offset like the app writes: 2026-03-01T23:10:00+06:00 */
function isoAt(ms, offMin) {
  const local = new Date(ms + offMin * 60000).toISOString().slice(0, 19);
  if (offMin === 0) return local + "Z";
  const a = Math.abs(offMin);
  return local + (offMin < 0 ? "-" : "+") + String(Math.floor(a / 60)).padStart(2, "0") + ":" + String(a % 60).padStart(2, "0");
}
const localDate = (ms, offMin) => new Date(ms + offMin * 60000).toISOString().slice(0, 10);

/** Epoch ms of local midnight `daysAgo` days before today, in a fixed-offset zone. */
function localMidnight(daysAgo, offMin) {
  const nowLocal = Date.now() + offMin * 60000;
  const midLocal = Math.floor(nowLocal / DAY) * DAY - daysAgo * DAY;
  return midLocal - offMin * 60000;
}

/** 10-minute HR bucket rows covering whole local days */
function hrDayRows(daysAgoList, offMin, opts) {
  opts = opts || {};
  const rows = [];
  for (const da of daysAgoList) {
    const mid = localMidnight(da, offMin);
    for (let b = 0; b < 144; b++) {
      const s = mid + b * BUCKET;
      const v = opts.value ? opts.value(s, da, b) : 70;
      const mx = opts.max ? opts.max(s, da, b) : v + 10;
      rows.push({
        id: `hr|600|${Math.floor(s / BUCKET)}|${PKG}`, category: "Vitals", date: localDate(s, offMin),
        startTime: isoAt(s, offMin), endTime: isoAt(s + BUCKET, offMin), metric: "HeartRate",
        value: v, unit: "bpm", details: `min=${v - 10}; max=${mx}; n=10`, source: PKG,
      });
    }
  }
  return rows;
}

function readTable(sheet) {
  const v = sheet.getRange(1, 1, Math.max(1, sheet.getLastRow()), Math.max(1, sheet.getLastColumn())).getValues();
  const head = v.shift();
  return v.map((r) => Object.fromEntries(head.map((h, i) => [h, r[i]])));
}

function setup(opts) {
  const env = makeEnv(opts);
  env.token = env.g.getToken_(true);
  return env;
}

/* ---------------- tests ---------------- */

test("a. empty new sheet: rebuildAll works", () => {
  const env = makeEnv();
  const res = env.g.rebuildAll(env.ss);
  assert.strictEqual(res.days, 0);
  for (const n of ["START_HERE_for_AI", "LLM_Packet", "Daily_Summary", "Data_Health", "My_Notes", "Events"]) assert.ok(env.ss.getSheetByName(n), n + " missing");
  env.g.onOpen();
  assert.deepStrictEqual(env.menu[0], ["Connect your phone", "connectPhone"]);
  assert.ok(env.menu.some((m) => m[1] === "resetConnection"));
});

test("b. ping: not set up, wrong secret, right secret + tz", () => {
  const env = makeEnv({ tz: "Asia/Dhaka" });
  let r = env.post({ secret: "anything", ping: true });
  assert.strictEqual(r.ok, false);
  assert.ok(r.error.indexOf("Not set up yet") === 0, r.error);
  const tok = env.g.getToken_(true);
  assert.ok(/^[0-9a-f]{32}$/.test(tok), "token shape");
  assert.strictEqual(env.g.getToken_(true), tok, "token is stable");
  r = env.post({ secret: "wrong", ping: true });
  assert.ok(r.error.indexOf("Unauthorized") === 0, r.error);
  r = env.post({ ping: true });
  assert.ok(r.error.indexOf("Unauthorized") === 0, "missing secret");
  r = env.post({ secret: tok, ping: true, tz: "America/Los_Angeles" });
  assert.strictEqual(r.ok, true);
  assert.strictEqual(r.message, "Connected to your sheet!");
  assert.strictEqual(r.sheetTz, "America/Los_Angeles");
  assert.strictEqual(r.tzChanged, true);
  assert.strictEqual(env.ss.getSpreadsheetTimeZone(), "America/Los_Angeles");
  r = env.post({ secret: tok, ping: true, tz: "America/Los_Angeles" });
  assert.strictEqual(r.tzChanged, false);
  r = env.post({ secret: tok, ping: true, tz: "Not/AZone" });
  assert.strictEqual(r.ok, true);
  assert.strictEqual(r.tzChanged, false);
  assert.strictEqual(env.ss.getSpreadsheetTimeZone(), "America/Los_Angeles");
  // ping works while another sync holds the lock
  env.lockFree = false;
  r = env.post({ secret: tok, ping: true });
  assert.strictEqual(r.ok, true);
  r = env.post({ secret: tok, rows: [] });
  assert.ok(r.error.indexOf("Busy:") === 0);
  // bad JSON
  r = JSON.parse(env.g.doPost({ postData: { contents: "{nope" } }).getContent());
  assert.strictEqual(r.error, "Request body is not valid JSON");
});

test("b2. connect dialog, email, reset", () => {
  const env = makeEnv();
  env.g.connectPhone();
  assert.ok(/publish the web app/.test(env.dialogs[0].title), "deploy help when not deployed");
  env.serviceUrl = "https://script.google.com/macros/s/ABC/dev";
  env.g.connectPhone();
  assert.ok(/publish the web app/.test(env.dialogs[1].title), "deploy help for /dev url");
  env.serviceUrl = "https://script.google.com/macros/s/ABC/exec";
  env.g.connectPhone();
  const tok = env.props.SECRET_TOKEN;
  assert.ok(env.dialogs[2].html.indexOf("https://script.google.com/macros/s/ABC/exec#k=" + tok) >= 0);
  const msg = env.g.emailSetupCode();
  assert.ok(/Sent to owner@example.com/.test(msg));
  assert.strictEqual(env.mails.length, 1);
  assert.ok(env.mails[0].body.indexOf("#k=" + tok) >= 0);
  env.alertAnswer = "NO";
  env.g.resetConnection();
  assert.strictEqual(env.props.SECRET_TOKEN, tok, "NO keeps token");
  env.alertAnswer = "YES";
  env.g.resetConnection();
  assert.notStrictEqual(env.props.SECRET_TOKEN, tok, "YES rotates token");
  assert.ok(env.post({ secret: tok, ping: true }).error.indexOf("Unauthorized") === 0, "old token refused");
});

test("c. upsert: identical re-send is a no-op, changed value updates in place", () => {
  const env = setup();
  const rows = hrDayRows([3], -420).slice(0, 20);
  let r = env.post({ secret: env.token, finalize: false, rows });
  assert.deepStrictEqual([r.ok, r.inserted, r.updated], [true, 20, 0]);
  r = env.post({ secret: env.token, finalize: false, rows });
  assert.deepStrictEqual([r.ok, r.inserted, r.updated], [true, 0, 0]);
  const changed = JSON.parse(JSON.stringify(rows[5]));
  changed.value = 99;
  changed.details = "min=80; max=120; n=10";
  r = env.post({ secret: env.token, finalize: false, rows: [changed] });
  assert.deepStrictEqual([r.ok, r.inserted, r.updated], [true, 0, 1]);
  const sh = env.ss.getSheetByName("Vitals");
  assert.strictEqual(sh.getLastRow(), 21, "no new row");
  const row = sh.getRange(7, 1, 1, 9).getValues()[0];
  assert.strictEqual(row[0], changed.id);
  assert.strictEqual(row[5], 99);
  assert.strictEqual(row[7], "min=80; max=120; n=10");
  // finalize default rebuilds when something changed
  r = env.post({ secret: env.token, rows: [Object.assign({}, changed, { value: 98 })] });
  assert.strictEqual(r.updated, 1);
  assert.ok(env.ss.getSheetByName("Daily_Summary"), "rebuilt");
  assert.ok(Number(env.props.lastSyncAt) > Date.now() - 60000);
});

test("d. category whitelist and formula escaping", () => {
  const env = setup();
  const base = { date: "2026-01-05", startTime: "2026-01-05T10:00:00+06:00", endTime: "2026-01-05T10:10:00+06:00", unit: "x", details: "", source: "s" };
  const r = env.post({
    secret: env.token, finalize: false,
    rows: [
      Object.assign({}, base, { id: "e1", category: "Daily_Summary", metric: "Steps", value: 1 }),
      Object.assign({}, base, { id: "e2", category: "Evil", metric: "Steps", value: 1 }),
      Object.assign({}, base, { id: "e3", category: "START_HERE_for_AI", metric: "Steps", value: 1 }),
      Object.assign({}, base, { id: "n1", category: "Nutrition", metric: "Nutrition", value: '=HYPERLINK("http://x.test","click")' }),
      Object.assign({}, base, { id: "n2", category: "Nutrition", metric: "Hydration", value: "-3", details: "+SUM(A1)", source: "@evil" }),
      Object.assign({}, base, { id: "n3", category: "Nutrition", metric: "Hydration", value: 250, details: "-not a number" }),
    ],
  });
  assert.deepStrictEqual([r.ok, r.inserted], [true, 3]);
  assert.strictEqual(env.ss.getSheetByName("Evil"), null);
  assert.strictEqual(env.ss.getSheetByName("Daily_Summary"), null);
  assert.strictEqual(env.ss.getSheetByName("START_HERE_for_AI"), null);
  const v = env.ss.getSheetByName("Nutrition").getRange(2, 1, 3, 9).getValues();
  assert.strictEqual(v[0][5], '\'=HYPERLINK("http://x.test","click")');
  assert.strictEqual(v[1][5], -3, "negative number string stays numeric");
  assert.strictEqual(v[1][7], "'+SUM(A1)");
  assert.strictEqual(v[1][8], "'@evil");
  assert.strictEqual(v[2][5], 250);
  assert.strictEqual(v[2][7], "'-not a number");
  // re-sending the same escaped rows is a no-op
  const again = env.post({ secret: env.token, finalize: false, rows: [Object.assign({}, base, { id: "n1", category: "Nutrition", metric: "Nutrition", value: '=HYPERLINK("http://x.test","click")' })] });
  assert.deepStrictEqual([again.inserted, again.updated], [0, 0]);
});

test("e. time zone: +06:00 rows in a Los Angeles sheet keep 24h coverage", () => {
  const env = setup({ tz: "America/Los_Angeles" });
  const rows = hrDayRows([10, 9, 8], 360);
  const r = env.post({ secret: env.token, rows, finalize: true });
  assert.deepStrictEqual([r.ok, r.inserted], [true, 432]);
  assert.strictEqual(env.ss.getSpreadsheetTimeZone(), "America/Los_Angeles", "no tz sent, zone unchanged");
  const daily = readTable(env.ss.getSheetByName("Daily_Summary"));
  const want = [10, 9, 8].map((d) => localDate(localMidnight(d, 360) + 3600000, 360));
  for (const d of want) {
    const row = daily.find((x) => x.Date === d);
    assert.ok(row, "day " + d + " missing");
    assert.strictEqual(row.HR_Coverage_hrs, 24, `${d} coverage ${row.HR_Coverage_hrs}`);
    assert.strictEqual(row.Data_Flags, "", `${d} flagged: ${row.Data_Flags}`);
    assert.strictEqual(row.AvgHR_bpm, 70);
  }
  assert.strictEqual(daily.length, 3, "no shifted extra days");
});

test("e2. sleep bedtime/wake use the row's own clock", () => {
  const env = setup({ tz: "America/Los_Angeles" });
  const off = 360;
  const mid = localMidnight(5, off); // wake day midnight
  const s = mid - 60 * 60000; // 23:00 the evening before
  const e = mid + 7 * 3600000; // 07:00
  env.post({
    secret: env.token, finalize: true,
    rows: [{ id: "sl1", category: "Sleep", date: localDate(s, off), startTime: isoAt(s, off), endTime: isoAt(e, off), metric: "SleepSession", value: 480, unit: "min", details: "asleep=450; awake=30; deep=60; rem=90", source: PKG }],
  });
  const row = readTable(env.ss.getSheetByName("Daily_Summary")).find((x) => x.Date === localDate(e, off));
  assert.ok(row, "wake day row");
  assert.strictEqual(row.Bedtime, "23:00");
  assert.strictEqual(row.WakeTime, "07:00");
});

function seedCompaction(env, days) {
  const rows = hrDayRows(days, 360, {
    value: (s, da, b) => (b >= 60 && b < 66 ? 120 : 60 + (da % 7)), // 10:00-11:00 local is a workout
    max: (s, da, b) => (b >= 60 && b < 66 ? (b === 62 ? 150 : 130) : 75),
  });
  for (let i = 0; i < rows.length; i += 20000) {
    const r = env.post({ secret: env.token, finalize: false, rows: rows.slice(i, i + 20000) });
    assert.ok(r.ok, r.error);
  }
  return rows;
}

test("f. compaction: old HR rolled up, rows deleted, summaries unchanged, workout HR kept", () => {
  const env = setup({ tz: "Asia/Dhaka" });
  const threshold = env.eval("COMPACT_HR_WHEN_ROWS_OVER");
  const daysList = [];
  for (let d = 1; d <= Math.ceil(threshold / 144) + 2; d++) daysList.push(d);
  seedCompaction(env, daysList);
  const oldDay = daysList[daysList.length - 3];
  const wStart = localMidnight(oldDay, 360) + 10 * 3600000;
  env.post({
    secret: env.token, finalize: false,
    rows: [
      { id: "ex1", category: "Activity", date: localDate(wStart, 360), startTime: isoAt(wStart, 360), endTime: isoAt(wStart + 3600000, 360), metric: "ExerciseSession", value: 60, unit: "min", details: "ExerciseType_56", source: PKG },
      // single-bucket workout: 12:00-12:05 (bucket at 12:00 only)
      { id: "ex2", category: "Activity", date: localDate(wStart, 360), startTime: isoAt(wStart + 2 * 3600000, 360), endTime: isoAt(wStart + 2 * 3600000 + 300000, 360), metric: "ExerciseSession", value: 5, unit: "min", details: "ExerciseType_79", source: PKG },
      { id: "hr|live|old1", category: "Vitals", date: localDate(wStart, 360), startTime: isoAt(wStart, 360), endTime: isoAt(wStart, 360), metric: "HeartRate", value: 200, unit: "bpm", details: "", source: PKG },
    ],
  });
  const sh = env.ss.getSheetByName("Vitals");
  const before = sh.getLastRow() - 1;
  assert.ok(before > threshold, `seeded ${before} rows`);
  env.g.rebuildAll(env.ss);
  const dayKey = localDate(wStart, 360);
  const dailyBefore = readTable(env.ss.getSheetByName("Daily_Summary")).find((x) => x.Date === dayKey);
  const wBefore = readTable(env.ss.getSheetByName("Workouts")).filter((x) => x.Date === dayKey);
  assert.strictEqual(wBefore.find((w) => w.Type === "Running").Max_HR_bpm, 150, "max HR from max= tag");
  assert.strictEqual(wBefore.find((w) => w.Type === "Running").Avg_HR_bpm, 120);
  assert.ok(wBefore.find((w) => w.Type === "Walking").Avg_HR_bpm, "1-bucket workout enriched");

  const removed = env.g.compactOldHeartRate(env.ss, false);
  const after = sh.getLastRow() - 1;
  assert.ok(removed > 0, "removed " + removed);
  assert.strictEqual(after, before - removed);
  assert.strictEqual(sh.getMaxRows(), sh.getLastRow() + (sh.getMaxRows() - sh.getLastRow()), "sanity");
  assert.ok(sh.getMaxRows() <= after + 1 + 1000, `emptied rows deleted (max rows ${sh.getMaxRows()}, last ${sh.getLastRow()})`);
  const ids = sh.getRange(2, 1, after, 1).getValues().map((r) => r[0]);
  assert.ok(ids.some((id) => id.indexOf("hrday|" + dayKey + "|") === 0), "hrday row present");
  assert.ok(!ids.some((id) => id.indexOf("hr|live|") === 0), "old live row dropped");
  const recentKey = localDate(localMidnight(1, 360) + 3600000, 360);
  assert.ok(ids.some((id) => id.indexOf("hr|600|") === 0), "recent buckets kept");
  assert.ok(!ids.some((id) => id.indexOf("hrday|" + recentKey) === 0), "recent day not compacted");

  env.g.rebuildAll(env.ss);
  const dailyAfter = readTable(env.ss.getSheetByName("Daily_Summary")).find((x) => x.Date === dayKey);
  for (const k of ["AvgHR_bpm", "MinHR_bpm", "MaxHR_bpm", "HR_Coverage_hrs"]) assert.strictEqual(dailyAfter[k], dailyBefore[k], k);
  assert.strictEqual(dailyAfter.HR_Coverage_hrs, 24);
  const wAfter = readTable(env.ss.getSheetByName("Workouts")).filter((x) => x.Date === dayKey);
  assert.strictEqual(wAfter.find((w) => w.Type === "Running").Max_HR_bpm, 150, "workout HR survives compaction");
  assert.strictEqual(wAfter.find((w) => w.Type === "Running").Avg_HR_bpm, 120);
  const act = env.ss.getSheetByName("Activity").getRange(2, 1, 2, 9).getValues();
  assert.ok(/avgHR=120; maxHR=150/.test(act[0][7]), act[0][7]);

  // re-sent old buckets for a compacted day are skipped
  const resend = hrDayRows([oldDay], 360).slice(0, 5);
  const r = env.post({ secret: env.token, finalize: false, rows: resend });
  assert.deepStrictEqual([r.inserted, r.updated], [0, 0]);
});

test("f2. compaction: a failed write loses no stored HR rows", () => {
  const env = setup({ tz: "Asia/Dhaka" });
  seedCompaction(env, [50, 51, 52, 53, 2]);
  const sh = env.ss.getSheetByName("Vitals");
  const snapshot = JSON.stringify(sh.getRange(2, 1, sh.getLastRow() - 1, 9).getValues());
  env.ss.fault = { sheet: "Vitals", op: "setValues" };
  assert.throws(() => env.g.compactOldHeartRate(env.ss, true), /Injected fault/);
  const now = JSON.stringify(sh.getRange(2, 1, sh.getLastRow() - 1, 9).getValues());
  assert.strictEqual(now, snapshot, "Vitals rows unchanged after failed compaction");
  // and it works on the next try
  const removed = env.g.compactOldHeartRate(env.ss, true);
  assert.strictEqual(removed, 4 * 144 - 4);
  assert.strictEqual(sh.getLastRow() - 1, 144 + 4);
});

test("g. hr|live rows are ignored by summaries", () => {
  const env = setup({ tz: "Asia/Dhaka" });
  const rows = hrDayRows([4], 360);
  env.post({ secret: env.token, rows, finalize: true });
  const key = localDate(localMidnight(4, 360) + 3600000, 360);
  const a = readTable(env.ss.getSheetByName("Daily_Summary")).find((x) => x.Date === key);
  const s = localMidnight(4, 360) + 5 * 3600000;
  env.post({ secret: env.token, finalize: true, rows: [{ id: "hr|live|123", category: "Vitals", date: key, startTime: isoAt(s, 360), endTime: isoAt(s, 360), metric: "HeartRate", value: 220, unit: "bpm", details: "", source: PKG }] });
  const b = readTable(env.ss.getSheetByName("Daily_Summary")).find((x) => x.Date === key);
  assert.strictEqual(a.AvgHR_bpm, 70);
  assert.strictEqual(b.AvgHR_bpm, 70);
  assert.strictEqual(b.MaxHR_bpm, a.MaxHR_bpm);
});

test("h. raw tabs use 9 columns; old 26-column tabs are trimmed", () => {
  const env = setup();
  const old = env.ss.insertSheet("Nutrition");
  assert.strictEqual(old.getMaxColumns(), 26);
  old.getRange(1, 1, 1, 9).setValues([env.eval("HEADERS")]);
  const base = { date: "2026-01-05", startTime: "2026-01-05T10:00:00+06:00", endTime: "", unit: "kcal", details: "", source: "s" };
  const r = env.post({ secret: env.token, finalize: false, rows: [
    Object.assign({}, base, { id: "n1", category: "Nutrition", metric: "Nutrition", value: 500 }),
    Object.assign({}, base, { id: "s1", category: "Sleep", metric: "SleepSession", value: 400 }),
  ] });
  assert.strictEqual(r.inserted, 2);
  assert.strictEqual(old.getMaxColumns(), 9, "existing tab trimmed");
  assert.strictEqual(env.ss.getSheetByName("Sleep").getMaxColumns(), 9, "new tab has 9 columns");
  // a tab with data beyond column I is left alone
  const odd = env.ss.insertSheet("BodyMeasurements");
  odd.getRange(1, 12).setValue("my note");
  env.post({ secret: env.token, finalize: false, rows: [Object.assign({}, base, { id: "w1", category: "BodyMeasurements", metric: "Weight", value: 70 })] });
  assert.strictEqual(odd.getMaxColumns(), 26);
});

test("i. cell limit: appends refused near 10M cells, updates still allowed", () => {
  const env = setup();
  const base = { date: "2026-01-05", startTime: "2026-01-05T10:00:00+06:00", endTime: "", unit: "kcal", details: "", source: "s" };
  let r = env.post({ secret: env.token, finalize: false, rows: [Object.assign({}, base, { id: "n1", category: "Nutrition", metric: "Nutrition", value: 500 })] });
  assert.strictEqual(r.inserted, 1);
  const big = env.ss.insertSheet("Filler");
  big.maxRows = 340000; // 340,000 x 26 = 8.84M cells
  r = env.post({ secret: env.token, finalize: false, rows: [Object.assign({}, base, { id: "n2", category: "Nutrition", metric: "Nutrition", value: 1 })] });
  assert.strictEqual(r.inserted, 1, "still under the limit");
  big.maxRows = 350000; // 9.1M
  r = env.post({ secret: env.token, finalize: false, rows: [Object.assign({}, base, { id: "n3", category: "Nutrition", metric: "Nutrition", value: 1 })] });
  assert.strictEqual(r.ok, false);
  assert.ok(/almost full/.test(r.error), r.error);
  assert.strictEqual(env.ss.getSheetByName("Nutrition").getLastRow(), 3, "nothing appended");
  r = env.post({ secret: env.token, finalize: false, rows: [Object.assign({}, base, { id: "n1", category: "Nutrition", metric: "Nutrition", value: 600 })] });
  assert.deepStrictEqual([r.ok, r.updated], [true, 1], "update allowed when full");
});

test("j. stale alerts capped at 3, reset by any successful sync", () => {
  const env = setup();
  env.props.lastSyncAt = String(Date.now() - 100 * 3600000);
  for (let i = 0; i < 5; i++) {
    env.props.lastStaleAlert = "0"; // pretend a day passed
    env.g.checkStale();
  }
  assert.strictEqual(env.mails.length, 3);
  const r = env.post({ secret: env.token, rows: [] }); // empty sync still proves the phone is alive
  assert.strictEqual(r.ok, true);
  assert.strictEqual(env.props.staleAlertCount, "0");
  assert.ok(Number(env.props.lastSyncAt) > Date.now() - 60000);
  const f = env.post({ secret: env.token, finalizeOnly: true });
  assert.deepStrictEqual([f.ok, f.finalized], [true, true]);
});

test("k. busy lock: menu actions tell the user", () => {
  const env = setup();
  env.lockFree = false;
  env.g.menuRebuild();
  env.g.menuCompact();
  assert.strictEqual(env.alerts.filter((a) => a === "Another sync is running, try again in a minute.").length, 2);
  env.uiAvailable = false;
  env.g.dailyMaintenance(); // trigger context: no UI, must not throw
});

test("l. source choice: preferred source skipped when under half of the biggest", () => {
  const env = setup({ tz: "Asia/Dhaka" });
  env.eval('PREFERRED_SOURCES.push("watch")');
  const mk = (id, src, v, date) => ({ id, category: "Activity", date, startTime: date + "T08:00:00+06:00", endTime: date + "T20:00:00+06:00", metric: "Steps", value: v, unit: "count", details: "", source: src });
  const d1 = localDate(localMidnight(3, 360) + 3600000, 360);
  const d2 = localDate(localMidnight(4, 360) + 3600000, 360);
  env.post({ secret: env.token, finalize: true, rows: [mk("a", "watch", 3000, d1), mk("b", "phone", 9000, d1), mk("c", "watch", 6000, d2), mk("d", "phone", 9000, d2)] });
  const daily = readTable(env.ss.getSheetByName("Daily_Summary"));
  assert.strictEqual(daily.find((x) => x.Date === d1).Steps, 9000);
  assert.strictEqual(daily.find((x) => x.Date === d2).Steps, 6000);
});

test("l2. My_Notes Trust_first decides between apps, and is not a fact about the person", () => {
  const env = setup({ tz: "Asia/Dhaka" });
  const mk = (id, src, v, date) => ({ id, category: "Activity", date, startTime: date + "T08:00:00+06:00", endTime: date + "T20:00:00+06:00", metric: "Steps", value: v, unit: "count", details: "", source: src });
  const d1 = localDate(localMidnight(3, 360) + 3600000, 360);
  const rows = [mk("a", "com.fitbit.FitbitMobile", 6000, d1), mk("b", "com.google.android.apps.fitness", 6300, d1), mk("c", "takeout:Fitbit Air", 5900, d1)];
  const steps = () => readTable(env.ss.getSheetByName("Daily_Summary")).find((x) => x.Date === d1).Steps;
  env.post({ secret: env.token, finalize: true, rows });
  assert.strictEqual(steps(), 6300);
  const notes = env.ss.getSheetByName("My_Notes");
  const at = notes.getRange(1, 1, notes.getLastRow(), 1).getValues().findIndex((r) => r[0] === "Trust_first") + 1;
  assert.ok(at > 1, "new sheets offer the row");
  notes.getRange(at, 2).setValue("Fitbit");
  env.post({ secret: env.token, finalizeOnly: true });
  assert.strictEqual(steps(), 6000);
  notes.getRange(at, 2).setValue("takeout:fitbit, fitbit");
  env.post({ secret: env.token, finalizeOnly: true });
  assert.strictEqual(steps(), 5900);
  assert.ok(!/Trust_first/i.test(String(env.ss.getSheetByName("LLM_Packet").getRange(1, 1).getValue())));
  notes.getRange(at, 2).setValue("");
  env.post({ secret: env.token, finalizeOnly: true });
  assert.strictEqual(steps(), 6300, "clearing it goes back to the fullest app");
});

test("m. READ_TOKEN off by default; generic text for strangers", () => {
  const env = setup();
  const out = env.g.doGet({ parameter: { key: "" } }).getContent();
  assert.strictEqual(out, "Not available.");
  const out2 = env.g.doGet({ parameter: { key: env.token } }).getContent();
  assert.strictEqual(out2, "Not available.");
});

const failed = results.filter((r) => !r[0]).length;
console.log(`\n${results.length - failed} passed, ${failed} failed`);
process.exit(failed ? 1 : 0);
