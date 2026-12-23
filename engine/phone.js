// Phone entry points for running Code.gs inside the app (QuickJS).
// The app evaluates one script: engine/sheet-mock.js + google-apps-script/Code.gs + this file, then calls the
// hes* functions below. Input comes from the host function hesInput() (a JSON string), output is a JSON string.
//
// The in-memory spreadsheet here is the app's local copy of the user's Google Sheet. After each step the app
// asks hesPlan() for the cells that changed since the last hesCommit(), writes exactly those through the Sheets
// API, then commits and saves hesState() to disk.

/* Code.gs reads these as globals; hesOpen() fills them in. */
var SpreadsheetApp, Utilities, LockService, PropertiesService, ContentService, MailApp, Session, ScriptApp, HtmlService, Logger;
if (typeof console === "undefined") globalThis.console = { log() {}, warn() {}, error() {}, info() {} };
// QuickJS has no Intl: give whole numbers the same "1,234,567" grouping Apps Script prints.
if ((1234567).toLocaleString() !== "1,234,567") {
  const plain = Number.prototype.toLocaleString;
  Number.prototype.toLocaleString = function () {
    const n = Number(this);
    if (!Number.isInteger(n)) return plain.call(n);
    return (n < 0 ? "-" : "") + String(Math.abs(n)).replace(/\B(?=(\d{3})+(?!\d))/g, ",");
  };
}

var HES = { env: null, snap: null };
/** Tabs the user types into: the app reads them from the real sheet before each run. */
var HES_USER_TABS = ["My_Notes", "Events"];

/** 53-bit string hash (cyrb53). */
function hesHash(str) {
  let h1 = 0xdeadbeef, h2 = 0x41c6ce57;
  for (let i = 0; i < str.length; i++) {
    const ch = str.charCodeAt(i);
    h1 = Math.imul(h1 ^ ch, 2654435761);
    h2 = Math.imul(h2 ^ ch, 1597334677);
  }
  h1 = Math.imul(h1 ^ (h1 >>> 16), 2246822507) ^ Math.imul(h2 ^ (h2 >>> 13), 3266489909);
  h2 = Math.imul(h2 ^ (h2 >>> 16), 2246822507) ^ Math.imul(h1 ^ (h1 >>> 13), 3266489909);
  return 4294967296 * (2097151 & h2) + (h1 >>> 0);
}

/** What a cell looks like in the real sheet (written with valueInputOption=RAW, so no apostrophe escaping). */
function hesCell(v) {
  if (v === undefined || v === null) return "";
  if (v instanceof Date) return Utilities.formatDate(v, HES.env.ss.getSpreadsheetTimeZone(), "yyyy-MM-dd HH:mm:ss");
  if (typeof v === "number") return isFinite(v) ? v : "";
  if (typeof v === "boolean") return v;
  const s = String(v);
  return s.charAt(0) === "'" ? s.slice(1) : s;
}

function hesRowOut(row, width) {
  const out = [];
  for (let j = 0; j < width; j++) out.push(hesCell(row ? row[j] : undefined));
  return out;
}

/** Hash of a row as the sheet shows it, trailing blanks ignored. */
function hesRowHash(row) {
  const cells = hesRowOut(row, row ? row.length : 0);
  while (cells.length && cells[cells.length - 1] === "") cells.pop();
  return hesHash(JSON.stringify(cells));
}

function hesSnapshot() {
  const snap = {};
  for (const sh of HES.env.ss.getSheets()) {
    snap[sh.getName()] = { hashes: sh.rows.map(hesRowHash), lastCol: sh.getLastColumn() };
  }
  return snap;
}

/**
 * input: { tz, zones: {<tz>: table}, state: {ss, props} | null, sheetTabs: {<tab>: rows | null},
 *          missingTabs: [<tab>...], nowMs (tests only) }
 * sheetTabs: tabs as just read from the real sheet. They replace the local copy and become the baseline, so the
 * user's typing in My_Notes and Events is kept. null = the tab is missing on the sheet (it is recreated).
 * The app always sends My_Notes and Events; after a reinstall it sends every tab to adopt an existing sheet.
 * Without a saved state, any tab not in sheetTabs counts as not on the sheet yet.
 */
function hesOpen() {
  const input = JSON.parse(hesInput());
  if (input.nowMs) globalThis.Date = SheetMock.fixedClock(Date, input.nowMs);
  const zones = SheetMock.tableZones(input.zones || {});
  const uuid = () => {
    let s = "";
    for (let i = 0; i < 32; i++) s += Math.floor(Math.random() * 16).toString(16);
    return s.slice(0, 8) + "-" + s.slice(8, 12) + "-" + s.slice(12, 16) + "-" + s.slice(16, 20) + "-" + s.slice(20);
  };
  const utilities = SheetMock.makeUtilities(zones, uuid);
  const hasState = !!(input.state && input.state.ss);
  const ss = hasState ? SheetMock.loadSpreadsheet(input.state.ss, zones) : new SheetMock.Spreadsheet(input.tz || "UTC", zones, false);
  const env = SheetMock.newEnv(ss, utilities, { ui: false });
  env.props = (hasState && input.state.props) || {};
  const svc = SheetMock.makeServices(env);
  SpreadsheetApp = svc.SpreadsheetApp; Utilities = svc.Utilities; LockService = svc.LockService;
  PropertiesService = svc.PropertiesService; ContentService = svc.ContentService; MailApp = svc.MailApp;
  Session = svc.Session; ScriptApp = svc.ScriptApp; HtmlService = svc.HtmlService; Logger = svc.Logger;
  HES.env = env;

  if (input.tz) applyPhoneTimeZone_(ss, input.tz);
  getToken_(true);

  // Baseline: what the real sheet holds. The local copy as last pushed, if there is one...
  HES.snap = hasState ? hesSnapshot() : {};
  // ...with the tabs just read from the sheet laid over it.
  const read = input.sheetTabs || {};
  const RAW = typeof RAW_TABS !== "undefined" ? RAW_TABS : [];
  for (const name of Object.keys(read)) {
    let sh = ss.getSheetByName(name);
    const rows = read[name];
    if (rows === null) {
      if (sh) ss.deleteSheet(sh);
      delete HES.snap[name];
      continue;
    }
    if (!sh) sh = RAW.indexOf(name) >= 0 ? getOrCreateCategorySheet(ss, name) : getOutputSheet(ss, name);
    // Raw tabs: only the app's 9 columns; anything the user keeps to the right is theirs and never written
    const width = RAW.indexOf(name) >= 0 ? HEADERS.length : Infinity;
    sh.rows = rows.map((r) => (Array.isArray(r) ? r.slice(0, width).map((v) => (v === null || v === "" ? undefined : v)) : []));
    sh.trim();
    if (sh.maxRows < sh.rows.length) sh.maxRows = sh.rows.length;
    // An empty tab (e.g. the first tab of a brand-new spreadsheet) counts as new, so it gets its formatting
    if (sh.rows.length) HES.snap[name] = { hashes: sh.rows.map(hesRowHash), lastCol: sh.getLastColumn() };
    else delete HES.snap[name];
  }
  // Tabs the local copy has but the sheet lost (deleted or renamed by hand): written again in full.
  for (const name of input.missingTabs || []) delete HES.snap[name];
  ensureTemplates(ss); // My_Notes / Events missing on the sheet: recreated, and new to the baseline
  return JSON.stringify({ ok: true, tz: ss.getSpreadsheetTimeZone(), tabs: ss.getSheets().length });
}

/** input: the same payload the script route POSTs ({rows: [...]}). Raw tabs only; summaries come in hesFinalize. */
function hesIngest() {
  const payload = JSON.parse(hesInput());
  payload.secret = getToken_(false);
  payload.finalize = false;
  delete payload.finalizeOnly;
  delete payload.ping;
  return doPost({ postData: { contents: JSON.stringify(payload) } }).getContent();
}

/** Daily roll-up of old heart rate (what the script's daily trigger does), then rebuild every summary tab. */
function hesFinalize() {
  const ss = HES.env.ss;
  const tz = ss.getSpreadsheetTimeZone();
  const today = Utilities.formatDate(new Date(), tz, "yyyy-MM-dd");
  const props = HES.env.props;
  let compacted = 0;
  if (props.lastCompactDay !== today) {
    compacted = compactOldHeartRate(ss, false) || 0;
    props.lastCompactDay = today;
  }
  markSyncAlive_(null);
  const res = rebuildAll(ss);
  return JSON.stringify({ ok: true, days: res.days, compacted });
}

/**
 * Cells that changed since the last commit, for the Sheets API:
 * { tabs: [{name, index, rows, cols, meta, isNew}], updates: [{tab, row, values}], clears: [{tab, from, to}] }
 * row/from/to are 1-based sheet rows. Every changed row is written whole and padded, so stale cells are blanked.
 */
function hesPlan() {
  const ss = HES.env.ss;
  const snap = HES.snap || {};
  const tabs = [];
  const updates = [];
  const clears = [];
  ss.getSheets().forEach((sh, index) => {
    const name = sh.getName();
    const before = snap[name];
    const lastCol = sh.getLastColumn();
    const width = Math.max(1, lastCol, before ? before.lastCol : 0);
    tabs.push({ name, index, rows: Math.max(sh.getMaxRows(), sh.rows.length, 1), cols: Math.max(sh.getMaxColumns(), width), meta: sh.meta || {}, isNew: !before });
    const old = before ? before.hashes : [];
    let runStart = -1;
    const flush = (end) => {
      if (runStart < 0) return;
      const values = [];
      for (let i = runStart; i < end; i++) values.push(hesRowOut(sh.rows[i], width));
      updates.push({ tab: name, row: runStart + 1, values });
      runStart = -1;
    };
    for (let i = 0; i < sh.rows.length; i++) {
      const changed = i >= old.length || hesRowHash(sh.rows[i]) !== old[i];
      if (changed && runStart < 0) runStart = i;
      else if (!changed) flush(i);
    }
    flush(sh.rows.length);
    if (old.length > sh.rows.length) clears.push({ tab: name, from: sh.rows.length + 1, to: old.length });
  });
  return JSON.stringify({ tabs, updates, clears });
}

/** Per tab: its last row and that row's first cell, so the app can check the real sheet still ends the same way. */
function hesTabEnds() {
  const out = [];
  for (const sh of HES.env.ss.getSheets()) {
    const n = sh.rows.length;
    if (!n || !HES.snap || !HES.snap[sh.getName()]) continue;
    out.push({ name: sh.getName(), lastRow: n, first: hesCell(sh.rows[n - 1][0]), header: hesRowOut(sh.rows[0], Math.max(1, sh.getLastColumn())) });
  }
  return JSON.stringify(out);
}

/** input: [tab names] the real sheet no longer matches (edited by hand, restored from history): rewrite them in full. */
function hesForget() {
  for (const name of JSON.parse(hesInput())) if (HES.snap) delete HES.snap[name];
  return "ok";
}

/** The plan was written to the sheet: it is the new baseline. */
function hesCommit() {
  HES.snap = hesSnapshot();
  return "ok";
}

/** Everything needed to carry on next time (the app saves it to a file). */
function hesState() {
  return JSON.stringify({ v: 1, ss: SheetMock.saveSpreadsheet(HES.env.ss), props: HES.env.props });
}

/** The summary tabs, as the sheet shows them, for the app's dashboard. */
function hesDashboard() {
  const ss = HES.env.ss;
  // Summary tabs list the newest first: keep the header and the first `keep` rows
  const read = (name, keep) => {
    const sh = ss.getSheetByName(name);
    if (!sh || !sh.rows.length) return [];
    const width = Math.max(1, sh.getLastColumn());
    const rows = keep ? sh.rows.slice(0, keep + 1) : sh.rows;
    return rows.map((r) => hesRowOut(r, width));
  };
  return JSON.stringify({
    tz: ss.getSpreadsheetTimeZone(),
    lastSyncAt: Number(HES.env.props.lastSyncAt || 0),
    currentState: read("Current_State"),
    daily: read("Daily_Summary", 90),
    weekly: read("Weekly_Summary", 12),
    workouts: read("Workouts", 30),
    insights: read("Insights"),
    dataHealth: read("Data_Health"),
    startHere: read("START_HERE_for_AI"),
    trustFirst: trustedSources, // set from My_Notes by the rebuild just before
    packet: read("LLM_Packet", 1), // the one cell people paste into an AI chat
  });
}

/** Snapshot of every tab's values as the sheet shows them (tests). */
function hesAllTabs() {
  const out = {};
  for (const sh of HES.env.ss.getSheets()) {
    const width = Math.max(1, sh.getLastColumn());
    out[sh.getName()] = sh.rows.map((r) => hesRowOut(r, width));
  }
  return JSON.stringify(out);
}
