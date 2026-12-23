/**
 * Health Export Sync v3 - Google Apps Script receiver + AI-ready health workbook
 *
 * WHAT IT BUILDS (first tabs, in this order)
 *   START_HERE_for_AI  plain-language brief of how you're doing + how to read the sheet
 *   LLM_Packet         everything an AI needs in ONE cell: copy it, or download it, or use the read link
 *   Current_State      every metric: last full day, 7/30/90/365-day averages, your normal range, "unusual?" status
 *   Weekly_Summary     one row per week for the last year (trends live here)
 *   Daily_Summary      one row per day, with sleep timing, events and data-quality flags
 *   Workouts           one row per workout, with heart rate, intensity and distance where available
 *   Insights           your personal patterns (e.g. "more sleep -> lower resting HR"), weekday habits, streaks
 *   Data_Health        when each app last synced, row counts, spreadsheet size
 *   My_Notes           YOU fill this in once: age, height, goals, conditions, medication...
 *   Events             YOU log illness, travel, fasting, new meds... so the AI can explain odd weeks
 *
 * SETUP (no code editing needed)
 * 1. Make a copy of the template sheet (File -> Make a copy). Or, in your own blank sheet:
 *    Extensions -> Apps Script, replace everything in Code.gs with this file, and save.
 * 2. In the Apps Script editor: Deploy -> New deployment -> type: Web app,
 *    Execute as: Me, Who has access: Anyone -> Deploy. Allow the permissions Google asks for.
 * 3. Reload the sheet. Click Health Sync -> Connect your phone. Copy the setup code it shows
 *    (or email it to yourself) and paste it into the phone app. That's it.
 *    The app tells the sheet your phone's time zone, so dates and times match your clock.
 *    Also set Project Settings (gear icon) -> Time zone to your zone (e.g. "Asia/Dhaka"),
 *    so the morning refresh runs at your 5am.
 * 4. Health Sync -> Set up daily automation, once. This refreshes the sheet every morning,
 *    emails you if syncing stops, compacts old heart-rate data, and (optionally) emails you
 *    a weekly brief. "Rebuild everything now" works any time.
 * 5. Fill in My_Notes. Keep the spreadsheet private: Share -> General access -> Restricted.
 * Lost phone or shared the code by mistake? Health Sync -> Reset connection (new setup code).
 * If you ever update this file: Deploy -> Manage deployments -> Edit (pencil) -> Version:
 * New version -> Deploy. The URL stays the same, so the app keeps working.
 * Optional, advanced: Health Sync -> Import history loads a converted export (see importHistory).
 */

/* ============================== SETTINGS ============================== */

// The phone app's password lives in Script Properties (key SECRET_TOKEN). It is made for you the
// first time you click Health Sync -> Connect your phone. Nothing to fill in here.

// Optional read-only link for AIs that can open URLs. Leave "" to keep it OFF.
// If set (at least 20 characters, and not your setup code's token),
// <web app URL>?key=<READ_TOKEN> returns the LLM_Packet as plain text.
// Anyone with that full link can read your health summary, so only paste it where you trust.
const READ_TOKEN = "";

// When several apps record the same thing on the same day, the first match in this list wins
// (matched as lowercase text inside the source name). Empty = the most complete source wins.
// Example: ["takeout", "my watch app"] prefers imported history, then your watch's app.
// A preferred source is still skipped on a day where it has less than half of the biggest one.
const PREFERRED_SOURCES = [];
// The Trust_first row in My_Notes (one name, or several separated by commas) goes before this list.
let trustedSources = PREFERRED_SOURCES;
const ALERT_EMAIL = ""; // "" = the Google account that owns the script
const STALE_AFTER_HOURS = 48; // email you if nothing has synced for this long
const WEEKLY_EMAIL = true; // Monday-morning email with your brief
const COMPACT_HR_AFTER_DAYS = 45; // per-sample heart rate older than this is rolled up to 1 row/day
const COMPACT_HR_WHEN_ROWS_OVER = 50000; // ...but only once the Vitals tab is this big

/* ============================== CONSTANTS ============================== */

const HEADERS = ["ID", "Date", "StartTime", "EndTime", "Metric", "Value", "Unit", "Details", "Source"];
const TEXT_COLUMNS = 4;
// Raw tabs the phone may write to (also the category whitelist; "Profile" is handled separately).
// CycleTracking is stored but not summarised.
const RAW_TABS = ["Activity", "Sleep", "Vitals", "BodyMeasurements", "Nutrition", "CycleTracking"];
const MAX_CELLS = 9000000; // stop appending before Google's 10 million cell limit
const WEEKDAYS = ["Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"];
const CELL_CHAR_LIMIT = 48000;

const EXERCISE_TYPES = {
  0: "Other workout", 2: "Badminton", 4: "Baseball", 5: "Basketball", 8: "Cycling",
  9: "Stationary bike", 10: "Boot camp", 11: "Boxing", 13: "Calisthenics", 14: "Cricket",
  16: "Dancing", 25: "Elliptical", 26: "Exercise class", 27: "Fencing", 28: "American football",
  29: "Australian football", 31: "Frisbee", 32: "Golf", 33: "Guided breathing", 34: "Gymnastics",
  35: "Handball", 36: "HIIT", 37: "Hiking", 38: "Ice hockey", 39: "Ice skating",
  44: "Martial arts", 46: "Paddling", 47: "Paragliding", 48: "Pilates", 50: "Racquetball",
  51: "Rock climbing", 52: "Roller hockey", 53: "Rowing", 54: "Rowing machine", 55: "Rugby",
  56: "Running", 57: "Treadmill run", 58: "Sailing", 59: "Scuba diving", 60: "Skating",
  61: "Skiing", 62: "Snowboarding", 63: "Snowshoeing", 64: "Football (soccer)", 65: "Softball",
  66: "Squash", 68: "Stair climbing", 69: "Stair machine", 70: "Strength training",
  71: "Stretching", 72: "Surfing", 73: "Open-water swim", 74: "Pool swim", 75: "Table tennis",
  76: "Tennis", 78: "Volleyball", 79: "Walking", 80: "Water polo", 81: "Weightlifting",
  82: "Wheelchair", 83: "Yoga",
};

// better: +1 higher is better, -1 lower is better, 0 depends on the person
// minDiff: smallest change worth calling "unusual" even if it is statistically clear
const METRICS = [
  { key: "steps", label: "Steps", unit: "steps/day", dec: 0, better: 1 },
  { key: "distKm", label: "Distance", unit: "km/day", dec: 2, better: 1 },
  { key: "activeKcal", label: "Active calories", unit: "kcal/day", dec: 0, better: 1 },
  { key: "totalKcal", label: "Total calories burned", unit: "kcal/day", dec: 0, better: 0 },
  { key: "exerciseMin", label: "Logged exercise", unit: "min/day", dec: 0, better: 1 },
  { key: "azm", label: "Active Zone Minutes", unit: "min/day", dec: 0, better: 1 },
  { key: "asleepHrs", label: "Sleep", unit: "h/night", dec: 2, better: 0 },
  { key: "bedtime", label: "Bedtime", unit: "clock", dec: 0, better: 0, clock: true, minDiff: 20 },
  { key: "wakeTime", label: "Wake time", unit: "clock", dec: 0, better: 0, clock: true, minDiff: 20 },
  { key: "sleepEff", label: "Sleep efficiency", unit: "%", dec: 1, better: 1, minDiff: 2 },
  { key: "sleepScore", label: "Sleep score", unit: "/100", dec: 0, better: 1, minDiff: 3 },
  { key: "deepMin", label: "Deep sleep", unit: "min", dec: 0, better: 0 },
  { key: "remMin", label: "REM sleep", unit: "min", dec: 0, better: 0 },
  { key: "rhr", label: "Resting heart rate", unit: "bpm", dec: 0, better: -1, minDiff: 2 },
  { key: "avgHr", label: "Average heart rate", unit: "bpm", dec: 0, better: 0, minDiff: 3 },
  { key: "hrv", label: "HRV (RMSSD)", unit: "ms", dec: 1, better: 1, minDiff: 3 },
  { key: "spo2", label: "Blood oxygen (SpO2)", unit: "%", dec: 1, better: 1, minDiff: 1 },
  { key: "respRate", label: "Breathing rate (sleep)", unit: "breaths/min", dec: 1, better: 0, minDiff: 0.7 },
  { key: "skinTemp", label: "Skin temperature (night)", unit: "°C", dec: 2, better: 0, minDiff: 0.4 },
  { key: "readiness", label: "Readiness score", unit: "/100", dec: 0, better: 1, minDiff: 5 },
  { key: "stress", label: "Stress management score", unit: "/100", dec: 0, better: 1, minDiff: 5 },
  { key: "weight", label: "Weight", unit: "kg", dec: 1, better: 0, minDiff: 0.7 },
  { key: "bodyFat", label: "Body fat", unit: "%", dec: 1, better: 0 },
  { key: "nutrition", label: "Food logged", unit: "kcal/day", dec: 0, better: 0 },
  { key: "water", label: "Water logged", unit: "mL/day", dec: 0, better: 1 },
  { key: "hrCoverage", label: "Watch wear (hours with HR data)", unit: "h/day", dec: 1, better: 0 },
];
const METRIC_BY_KEY = Object.fromEntries(METRICS.map((m) => [m.key, m]));

/* ============================== ENDPOINTS ============================== */

function doPost(e) {
  // 1. Read the request and check the token BEFORE taking the lock, so strangers and pings never queue.
  //    Unauthenticated callers only ever get these fixed messages.
  let payload, ss;
  try {
    if (!e || !e.postData || !e.postData.contents) return jsonResponse({ ok: false, error: "Empty request body" });
    try {
      payload = JSON.parse(e.postData.contents);
    } catch (parseErr) {
      return jsonResponse({ ok: false, error: "Request body is not valid JSON" });
    }
    if (!payload || typeof payload !== "object") return jsonResponse({ ok: false, error: "Request body is not valid JSON" });
    const token = getToken_(false);
    if (!token) return jsonResponse({ ok: false, error: "Not set up yet: open your sheet and click Health Sync > Connect your phone." });
    if (typeof payload.secret !== "string" || payload.secret !== token) {
      return jsonResponse({ ok: false, error: "Unauthorized: the setup code does not match this sheet." });
    }
  } catch (err) {
    return jsonResponse({ ok: false, error: "Busy: the sheet could not be reached. Retry shortly." });
  }

  // 2. Ping: no lock needed
  if (payload.ping) {
    try {
      ss = SpreadsheetApp.getActiveSpreadsheet();
      const tzChanged = applyPhoneTimeZone_(ss, payload.tz);
      return jsonResponse({ ok: true, message: "Connected to your sheet!", sheetTz: ss.getSpreadsheetTimeZone(), tzChanged });
    } catch (err) {
      return jsonResponse({ ok: false, error: String(err && err.message ? err.message : err) });
    }
  }

  // 3. Writes: one at a time
  const lock = LockService.getScriptLock();
  if (!lock.tryLock(30000)) return jsonResponse({ ok: false, error: "Busy: another sync is running. Retry shortly." });

  try {
    ss = SpreadsheetApp.getActiveSpreadsheet();
    applyPhoneTimeZone_(ss, payload.tz);
    const tz = ss.getSpreadsheetTimeZone();

    if (payload.finalizeOnly) {
      const res = rebuildAll(ss);
      markSyncAlive_(null);
      return jsonResponse({ ok: true, finalized: true, days: res.days });
    }

    const rows = Array.isArray(payload.rows) ? payload.rows : [];
    let totalInserted = 0;
    let totalUpdated = 0;

    if (rows.length > 0) {
      const byCategory = {};
      const profileRows = [];
      for (const r of rows) {
        if (!r || typeof r !== "object") continue;
        const cat = String(r.category || "").trim();
        if (cat === "Profile") {
          if (r.metric) profileRows.push([String(r.metric).trim(), isBlank(r.value) ? "" : safeCell_(r.value)]);
          continue;
        }
        if (RAW_TABS.indexOf(cat) < 0) continue; // unknown category: skip this row, keep the rest
        (byCategory[cat] = byCategory[cat] || []).push(r);
      }

      // Plan every tab first, so nothing is written if the sheet is too full
      const plans = [];
      for (const [category, items] of Object.entries(byCategory)) {
        const sheet = getOrCreateCategorySheet(ss, category);
        const existing = readExistingRows_(sheet);

        // Days whose heart-rate samples were already rolled up: ignore re-sent samples for them
        const compacted = new Set();
        for (const id of existing.keys()) {
          if (id.indexOf("hrday|") === 0) {
            const parts = id.split("|");
            compacted.add(parts[1] + "|" + parts.slice(2).join("|"));
          }
        }

        const incoming = new Map(); // id -> row values (a later duplicate in the same batch wins)
        for (const item of items) {
          const id = String(item.id || "").trim();
          if (!id) continue;
          if (compacted.size && item.metric === "HeartRate") {
            const dk = normalizeDateKey(item.date || item.startTime, tz);
            const src = String(item.source || "unknown").trim() || "unknown";
            if (compacted.has(dk + "|" + src)) continue;
          }
          incoming.set(id, [
            id, asText(item.date), asText(item.startTime), asText(item.endTime),
            safeCell_(item.metric || ""), isBlank(item.value) ? "" : safeValue_(item.value),
            safeCell_(item.unit || ""), safeCell_(item.details || ""), safeCell_(item.source || ""),
          ]);
        }

        const toInsert = [];
        const toUpdate = []; // [rowNumber, values]
        for (const [id, values] of incoming) {
          const old = existing.get(id);
          if (!old) toInsert.push(values);
          else if (rowDiffers_(old.values, values)) toUpdate.push([old.row, values]);
        }
        if (toInsert.length || toUpdate.length) plans.push({ sheet, toInsert, toUpdate });
      }

      // Google stops a spreadsheet at 10 million cells; refuse new rows before that happens
      const inserts = plans.filter((p) => p.toInsert.length);
      if (inserts.length) {
        let cells = countCells_(ss);
        for (const p of inserts) {
          const extra = p.sheet.getLastRow() + p.toInsert.length - p.sheet.getMaxRows();
          if (extra > 0) cells += extra * p.sheet.getMaxColumns();
        }
        if (cells > MAX_CELLS) {
          return jsonResponse({ ok: false, error: "Sheet is almost full (Google's 10 million cell limit). Open the sheet and use Health Sync > Compact old heart-rate data now." });
        }
      }

      if (profileRows.length > 0) {
        ensureTemplates(ss);
        const notes = ss.getSheetByName("My_Notes");
        const nv = notes.getRange(2, 1, Math.max(1, notes.getLastRow() - 1), 2).getValues();
        for (const [k, v] of profileRows) {
          const i = nv.findIndex((row) => String(row[0]).trim().toLowerCase() === k.toLowerCase());
          if (i >= 0 && String(nv[i][1]).trim() === "" && !isBlank(v)) {
            notes.getRange(i + 2, 2).setValue(v);
            nv[i][1] = v;
            totalInserted++;
          }
        }
      }

      for (const { sheet, toInsert, toUpdate } of plans) {
        // Updates: one write per run of neighbouring rows
        toUpdate.sort((a, b) => a[0] - b[0]);
        for (let i = 0; i < toUpdate.length; ) {
          let j = i + 1;
          while (j < toUpdate.length && toUpdate[j][0] === toUpdate[j - 1][0] + 1) j++;
          const run = toUpdate.slice(i, j).map((u) => u[1]);
          sheet.getRange(toUpdate[i][0], 1, run.length, TEXT_COLUMNS).setNumberFormat("@");
          sheet.getRange(toUpdate[i][0], 1, run.length, HEADERS.length).setValues(run);
          i = j;
        }
        totalUpdated += toUpdate.length;

        if (toInsert.length > 0) {
          const startRow = sheet.getLastRow() + 1;
          ensureRows(sheet, startRow + toInsert.length - 1);
          sheet.getRange(startRow, 1, toInsert.length, TEXT_COLUMNS).setNumberFormat("@");
          sheet.getRange(startRow, 1, toInsert.length, HEADERS.length).setValues(toInsert);
          totalInserted += toInsert.length;
        }
      }
    }

    // Any successful authenticated request proves the phone is alive, even with nothing new
    markSyncAlive_(totalInserted);

    if (payload.finalize !== false && (totalInserted + totalUpdated > 0 || payload.finalize === true)) rebuildAll(ss);

    return jsonResponse({ ok: true, inserted: totalInserted, updated: totalUpdated });
  } catch (err) {
    return jsonResponse({ ok: false, error: String(err && err.message ? err.message : err) });
  } finally {
    lock.releaseLock();
  }
}

/** Optional read-only link: <web app URL>?key=READ_TOKEN */
function doGet(e) {
  const text = (t) => ContentService.createTextOutput(t).setMimeType(ContentService.MimeType.TEXT);
  let stored = null;
  try {
    stored = getToken_(false);
  } catch (err) {}
  const enabled = READ_TOKEN && READ_TOKEN.length >= 20 && READ_TOKEN !== stored;
  if (!enabled || !e || !e.parameter || e.parameter.key !== READ_TOKEN) return text("Not available.");
  const sheet = SpreadsheetApp.getActiveSpreadsheet().getSheetByName("LLM_Packet");
  return text(sheet ? String(sheet.getRange(1, 1).getValue() || "No data yet.") : "No data yet.");
}

/* ============================== CONNECTION (setup code) ============================== */

/** The phone app's password, kept in Script Properties. create=true makes one if missing. */
function getToken_(create) {
  const props = PropertiesService.getScriptProperties();
  let t = props.getProperty("SECRET_TOKEN");
  if (!t && create) {
    t = newToken_();
    props.setProperty("SECRET_TOKEN", t);
  }
  return t || null;
}

function newToken_() {
  const a = Utilities.getUuid().replace(/-/g, "");
  const b = Utilities.getUuid().replace(/-/g, "");
  return (a.slice(0, 16) + b.slice(16, 32)).toLowerCase();
}

/** The phone sends its IANA time zone; the sheet follows it so dates and clock times match. */
function applyPhoneTimeZone_(ss, tz) {
  if (typeof tz !== "string") return false;
  tz = tz.trim();
  if (!tz || tz.length > 64 || !/^[A-Za-z][A-Za-z0-9_+\-]*(\/[A-Za-z0-9_+\-]+)*$/.test(tz)) return false;
  try {
    Utilities.formatDate(new Date(), tz, "Z");
  } catch (e) {
    return false;
  }
  if (tz === ss.getSpreadsheetTimeZone()) return false;
  ss.setSpreadsheetTimeZone(tz);
  return true;
}

function markSyncAlive_(inserted) {
  const p = { lastSyncAt: String(Date.now()), staleAlertCount: "0" };
  if (inserted !== null) p.lastSyncInserted = String(inserted);
  PropertiesService.getScriptProperties().setProperties(p);
}

const WEB_APP_URL_RE = /^https:\/\/script\.google\.com\/(a\/[^\/]+\/)?macros\/s\/[A-Za-z0-9_-]+\/exec$/;

/**
 * "<web app URL>#k=<token>", or null if we do not know the live web app URL yet.
 * Outside the web app itself, getService().getUrl() can return the /dev test URL, which the phone cannot use,
 * so a URL the owner pasted in (Script Properties WEB_APP_URL) wins.
 */
function setupCode_() {
  const token = getToken_(true);
  const props = PropertiesService.getScriptProperties();
  let url = props.getProperty("WEB_APP_URL");
  if (!url) {
    try {
      url = ScriptApp.getService().getUrl();
    } catch (e) {}
    if (url && WEB_APP_URL_RE.test(url)) props.setProperty("WEB_APP_URL", url);
  }
  if (!url || !WEB_APP_URL_RE.test(url)) return null;
  return url + "#k=" + token;
}

/** Called from the Connect dialog when the owner pastes the Web app URL by hand. Returns the setup code. */
function saveWebAppUrl(url) {
  url = String(url || "").trim();
  if (/\/dev$/.test(url)) throw new Error("That is the test URL (ends in /dev). Copy the Web app URL that ends in /exec.");
  if (!WEB_APP_URL_RE.test(url)) throw new Error("That does not look like a Web app URL. It starts with https://script.google.com/macros/s/ and ends in /exec.");
  PropertiesService.getScriptProperties().setProperty("WEB_APP_URL", url);
  return setupCode_();
}

function htmlEscape_(s) {
  return String(s).replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/"/g, "&quot;");
}

function connectPhone() {
  const ui = SpreadsheetApp.getUi();
  const code = setupCode_();
  const style = "<style>body{font-family:Arial,sans-serif;font-size:14px;line-height:1.5}ol li{margin-bottom:6px}" +
    "textarea{width:100%;height:90px;font-family:monospace;font-size:13px}button{margin:8px 8px 0 0;padding:8px 14px;font-size:14px}</style>";
  if (!code) {
    const html =
      style +
      "<p>Almost there. Your sheet needs to be published as a web app once, so the phone can send data to it.</p>" +
      "<ol>" +
      "<li>Click <b>Extensions &gt; Apps Script</b>.</li>" +
      "<li>In the top right, click <b>Deploy &gt; New deployment</b>.</li>" +
      "<li>Click the gear icon next to \"Select type\" and choose <b>Web app</b>.</li>" +
      "<li>Set <b>Execute as: Me</b> and <b>Who has access: Anyone</b>.</li>" +
      "<li>Click <b>Deploy</b>. If Google asks, click <b>Authorize access</b> and allow it " +
      "(you may need to click Advanced, then Go to the project).</li>" +
      "<li>Google shows a <b>Web app URL</b> ending in <b>/exec</b>. Copy it and paste it here:</li>" +
      "</ol>" +
      '<input id="url" style="width:100%;font-size:13px;padding:6px" placeholder="https://script.google.com/macros/s/.../exec">' +
      '<div><button id="save" onclick="saveUrl()">Save and show my setup code</button></div>' +
      '<p id="msg"></p><textarea id="code" readonly style="display:none" onclick="this.select()"></textarea>' +
      "<p>\"Anyone\" only means the phone app can reach the sheet without signing in. " +
      "Nobody can read or write your data without your setup code.</p>" +
      "<script>" +
      "function say(t){document.getElementById('msg').textContent=t;}" +
      "function saveUrl(){document.getElementById('save').disabled=true;say('Saving...');" +
      "google.script.run.withSuccessHandler(function(c){var t=document.getElementById('code');t.value=c;t.style.display='block';" +
      "say('Done. Copy this setup code into the phone app. Next time, Health Sync > Connect your phone shows it straight away.');})" +
      ".withFailureHandler(function(e){say(e.message);document.getElementById('save').disabled=false;})" +
      ".saveWebAppUrl(document.getElementById('url').value);}" +
      "</script>";
    ui.showModalDialog(HtmlService.createHtmlOutput(html).setWidth(560).setHeight(560), "One more step: publish the web app");
    return;
  }
  const html =
    style +
    "<p>Copy this setup code and paste it into the phone app (Setup code box). " +
    "Treat it like a password: anyone who has it can write to this sheet.</p>" +
    '<textarea id="code" readonly onclick="this.select()">' + htmlEscape_(code) + "</textarea>" +
    '<div><button onclick="copyCode()">Copy</button><button id="mail" onclick="mailCode()">Email it to me</button></div>' +
    '<p id="msg"></p>' +
    "<p>Easiest on a phone: click <b>Email it to me</b>, open the email on your phone, copy the code, and paste it into the app.</p>" +
    "<script>" +
    "function say(t){document.getElementById('msg').textContent=t;}" +
    "function copyCode(){var t=document.getElementById('code');t.focus();t.select();" +
    "try{if(navigator.clipboard){navigator.clipboard.writeText(t.value).then(function(){say('Copied.');},function(){document.execCommand('copy');say('Copied.');});}" +
    "else{document.execCommand('copy');say('Copied.');}}catch(e){say('Select the text and press Ctrl+C to copy.');}}" +
    "function mailCode(){document.getElementById('mail').disabled=true;say('Sending...');" +
    "google.script.run.withSuccessHandler(function(m){say(m);}).withFailureHandler(function(e){say('Could not send the email: '+e.message);" +
    "document.getElementById('mail').disabled=false;}).emailSetupCode();}" +
    "</script>";
  ui.showModalDialog(HtmlService.createHtmlOutput(html).setWidth(520).setHeight(360), "Connect your phone");
}

/** Called from the Connect dialog. Sends the setup code to the sheet owner's own address. */
function emailSetupCode() {
  const code = setupCode_();
  if (!code) throw new Error("The web app is not deployed yet.");
  const to = Session.getEffectiveUser().getEmail();
  if (!to) throw new Error("Could not find your email address.");
  MailApp.sendEmail(
    to,
    "Your Health Sync setup code",
    "Open this email on your phone, copy the code below, and paste it into the Health Sync app (Setup code box).\n\n" +
      code +
      "\n\nTreat it like a password. If it ever leaks, open the sheet and use Health Sync > Reset connection (new setup code).\n\n" +
      SpreadsheetApp.getActiveSpreadsheet().getUrl()
  );
  return "Sent to " + to + ". Check your inbox on the phone.";
}

function resetConnection() {
  const ui = SpreadsheetApp.getUi();
  const answer = ui.alert(
    "Reset connection?",
    "This makes a new setup code. Your phone stops syncing until you paste the new code into the app. Continue?",
    ui.ButtonSet.YES_NO
  );
  if (answer !== ui.Button.YES) return;
  PropertiesService.getScriptProperties().setProperty("SECRET_TOKEN", newToken_());
  connectPhone();
}

/* ============================== MENU & AUTOMATION ============================== */

function onOpen() {
  SpreadsheetApp.getUi()
    .createMenu("Health Sync")
    .addItem("Connect your phone", "connectPhone")
    .addItem("Rebuild everything now", "menuRebuild")
    .addItem("Email me the brief now", "weeklyDigest")
    .addSeparator()
    .addItem("Set up daily automation", "setupAutomation")
    .addItem("Compact old heart-rate data now", "menuCompact")
    .addItem("Import history (optional, advanced)", "importHistory")
    .addItem("Reset connection (new setup code)", "resetConnection")
    .addToUi();
}

/** Runs fn under the script lock. Returns null (and tells the user, if someone is looking) when busy. */
function withLock(fn) {
  const lock = LockService.getScriptLock();
  if (!lock.tryLock(60000)) {
    try {
      SpreadsheetApp.getUi().alert("Another sync is running, try again in a minute.");
    } catch (e) {} // no UI in timed triggers
    return null;
  }
  try {
    return fn();
  } finally {
    lock.releaseLock();
  }
}

function menuRebuild() {
  withLock(() => rebuildAll(SpreadsheetApp.getActiveSpreadsheet()));
}

function menuCompact() {
  const removed = withLock(() => {
    const ss = SpreadsheetApp.getActiveSpreadsheet();
    const n = compactOldHeartRate(ss, true);
    rebuildAll(ss);
    return n;
  });
  if (removed === null) return;
  try {
    SpreadsheetApp.getUi().alert(`Rolled up old heart-rate samples: ${removed || 0} rows removed.`);
  } catch (e) {}
}

function setupAutomation() {
  for (const t of ScriptApp.getProjectTriggers()) {
    if (["dailyMaintenance", "weeklyDigest"].indexOf(t.getHandlerFunction()) >= 0) ScriptApp.deleteTrigger(t);
  }
  ScriptApp.newTrigger("dailyMaintenance").timeBased().everyDays(1).atHour(5).create();
  if (WEEKLY_EMAIL) {
    ScriptApp.newTrigger("weeklyDigest").timeBased().onWeekDay(ScriptApp.WeekDay.MONDAY).atHour(8).create();
  }
  try {
    SpreadsheetApp.getUi().alert(
      "Done. The sheet will refresh every morning around 5am" +
        (WEEKLY_EMAIL ? ", and you'll get a brief by email every Monday around 8am." : ".") +
        ` You'll also get an email if nothing syncs for ${STALE_AFTER_HOURS} hours.`
    );
  } catch (e) {}
}

function dailyMaintenance() {
  withLock(() => {
    const ss = SpreadsheetApp.getActiveSpreadsheet();
    compactOldHeartRate(ss, false);
    rebuildAll(ss);
  });
  checkStale();
}

function checkStale() {
  const props = PropertiesService.getScriptProperties();
  const last = Number(props.getProperty("lastSyncAt") || 0);
  if (!last) return;
  const hours = (Date.now() - last) / 3600000;
  const lastAlert = Number(props.getProperty("lastStaleAlert") || 0);
  const sent = Number(props.getProperty("staleAlertCount") || 0); // reset to 0 by every successful sync
  if (hours > STALE_AFTER_HOURS && Date.now() - lastAlert > 23 * 3600000 && sent < 3) {
    sendEmail(
      `Health sync: no new data for ${Math.round(hours)} hours`,
      `Your health sheet hasn't received any data for ${Math.round(hours)} hours.\n\n` +
        "Check that the phone app is still running, logged in, and allowed to run in the background " +
        "(battery optimisation often kills sync apps), and that the watch is syncing to its own app.\n\n" +
        SpreadsheetApp.getActiveSpreadsheet().getUrl()
    );
    props.setProperties({ lastStaleAlert: String(Date.now()), staleAlertCount: String(sent + 1) });
  }
}

function weeklyDigest() {
  const res = withLock(() => rebuildAll(SpreadsheetApp.getActiveSpreadsheet()));
  if (!res) return;
  sendEmail(
    "Your weekly health brief",
    res.brief.join("\n") + "\n\nFull sheet: " + SpreadsheetApp.getActiveSpreadsheet().getUrl()
  );
}

function sendEmail(subject, body) {
  const to = ALERT_EMAIL || Session.getEffectiveUser().getEmail();
  if (to) MailApp.sendEmail(to, subject, body);
}

/* ============================== HISTORY IMPORT ============================== */

/**
 * Optional, advanced: one-time (repeatable) import of older history converted from a Google
 * Health Takeout export with the converter script. Most people never need this.
 * 1. File -> Import -> Upload health_history_import.csv -> Import location: "Insert new sheet(s)",
 *    and UNTICK "Convert text to numbers, dates, and formulas".
 * 2. Health Sync -> Import history. Rows already in the sheet are skipped, so re-importing a newer
 *    export later only adds the new days. The upload tab is deleted afterwards.
 */
function importHistory() {
  const ss = SpreadsheetApp.getActiveSpreadsheet();
  const staging = ss.getSheets().find((sh) => sh.getName().toLowerCase().indexOf("health_history_import") === 0);
  const say = (m) => {
    try {
      SpreadsheetApp.getUi().alert(m);
    } catch (e) {
      Logger.log(m);
    }
  };
  if (!staging) return say('No tab named "health_history_import" found. Upload the CSV with File -> Import -> Insert new sheet(s) first.');

  const result = withLock(() => {
    const data = staging.getDataRange().getValues();
    const head = data.shift().map((h) => String(h).trim());
    const col = (n) => head.indexOf(n);
    if (col("Category") < 0 || col("ID") < 0) throw new Error("That tab doesn't look like a health_history_import file.");

    const byCat = {};
    const profile = [];
    for (const row of data) {
      const cat = String(row[col("Category")] || "").trim();
      if (!cat || (cat !== "Profile" && RAW_TABS.indexOf(cat) < 0)) continue;
      if (cat === "Profile") {
        profile.push([String(row[col("Metric")]), row[col("Value")]]);
        continue;
      }
      (byCat[cat] = byCat[cat] || []).push(HEADERS.map((h) => {
        const v = row[col(h)];
        return h === "Date" || h === "StartTime" || h === "EndTime" || h === "ID" ? asText(v) : v;
      }));
    }

    const counts = {};
    for (const [cat, rows] of Object.entries(byCat)) {
      const sheet = getOrCreateCategorySheet(ss, cat);
      const ids = getExistingIdSet(sheet);
      const fresh = rows.filter((r) => r[0] && !ids.has(String(r[0]).trim()));
      if (fresh.length) {
        const start = sheet.getLastRow() + 1;
        ensureRows(sheet, start + fresh.length - 1);
        sheet.getRange(start, 1, fresh.length, TEXT_COLUMNS).setNumberFormat("@");
        sheet.getRange(start, 1, fresh.length, HEADERS.length).setValues(fresh);
      }
      counts[cat] = fresh.length;
    }

    // Fill empty My_Notes values (never overwrites what you typed)
    ensureTemplates(ss);
    const notes = ss.getSheetByName("My_Notes");
    const nv = notes.getRange(2, 1, Math.max(1, notes.getLastRow() - 1), 2).getValues();
    for (const [k, v] of profile) {
      const i = nv.findIndex((r) => String(r[0]).trim().toLowerCase() === k.toLowerCase());
      if (i >= 0 && String(nv[i][1]).trim() === "") notes.getRange(i + 2, 2).setValue(v);
    }

    ss.deleteSheet(staging);
    rebuildAll(ss);
    return counts;
  });
  if (!result) return; // withLock already said "another sync is running"
  say("Imported: " + Object.entries(result).map(([k, v]) => `${k} ${v} rows`).join(", ") + ". All summary tabs have been rebuilt.");
}

/* ============================== REBUILD ============================== */

function rebuildAll(ss) {
  const tz = ss.getSpreadsheetTimeZone();
  const today = Utilities.formatDate(new Date(), tz, "yyyy-MM-dd");

  ensureTemplates(ss);
  const profile = readProfile(ss);
  const events = readEvents(ss, tz);

  const loaded = loadDays(ss, tz, today, profile);
  const days = loaded.days;
  for (const d of days) d.events = eventsOn(events, d.date).join("; ");

  const stats = computeStats(days, today);
  const weeks = computeWeeks(days, today);
  const insights = computeInsights(days, today, profile);
  const health = computeDataHealth(ss, loaded.sourceStats, tz);
  const brief = buildBrief({ days, today, stats, profile, events, insights, health, tz });

  writeDaily(ss, days);
  writeWorkouts(ss, loaded.workouts);
  writeCurrentState(ss, stats);
  writeWeekly(ss, weeks);
  writeInsights(ss, insights);
  writeDataHealth(ss, health);
  const packet = buildPacket({ days, today, stats, weeks, profile, events, insights, health, brief, workouts: loaded.workouts, tz });
  writePacket(ss, packet);
  writeStartHere(ss, brief, tz);

  const old = ss.getSheetByName("README_for_AI");
  if (old) ss.deleteSheet(old);

  return { days: days.length, brief };
}

/* ============================== SHEET HELPERS ============================== */

function getOrCreateCategorySheet(ss, name) {
  let sheet = ss.getSheetByName(name);
  if (!sheet) {
    sheet = ss.insertSheet(name);
    // Raw tabs only need 9 columns; the default 26 would waste most of the 10M cell budget
    if (sheet.getMaxColumns() > HEADERS.length) sheet.deleteColumns(HEADERS.length + 1, sheet.getMaxColumns() - HEADERS.length);
    sheet.getRange(1, 1, sheet.getMaxRows(), TEXT_COLUMNS).setNumberFormat("@");
    sheet.getRange(1, 1, 1, HEADERS.length).setValues([HEADERS]).setFontWeight("bold");
    sheet.setFrozenRows(1);
  } else if (sheet.getMaxColumns() > HEADERS.length && sheet.getLastColumn() <= HEADERS.length) {
    sheet.deleteColumns(HEADERS.length + 1, sheet.getMaxColumns() - HEADERS.length); // empty extra columns
  }
  return sheet;
}

/** All rows of a raw tab: id -> {row (sheet row number), values (columns A..I)} */
function readExistingRows_(sheet) {
  const map = new Map();
  const lastRow = sheet.getLastRow();
  if (lastRow <= 1) return map;
  const data = sheet.getRange(2, 1, lastRow - 1, HEADERS.length).getValues();
  for (let i = 0; i < data.length; i++) {
    const id = String(data[i][0] || "").trim();
    if (id && !map.has(id)) map.set(id, { row: i + 2, values: data[i] });
  }
  return map;
}

/** True when any of Date..Source differs (compared as text; a formula-escaping apostrophe is ignored). */
function rowDiffers_(oldRow, newRow) {
  const norm = (v) => {
    const s = asText(v);
    return s.charAt(0) === "'" ? s.slice(1) : s;
  };
  for (let c = 1; c < HEADERS.length; c++) {
    if (norm(oldRow[c]) !== norm(newRow[c])) return true;
  }
  return false;
}

/** Text that a spreadsheet would run as a formula (= + - @) gets a leading apostrophe. Numbers stay numbers. */
function safeCell_(v) {
  if (typeof v !== "string") return v;
  if (/^[=+\-@]/.test(v) && !(v.trim() !== "" && isFinite(Number(v)))) return "'" + v;
  return v;
}

/** Value column: numbers stay numbers; any other text is stored as text, so Sheets never turns "1/2" into a date. */
function safeValue_(v) {
  if (typeof v !== "string" || v.trim() === "" || isFinite(Number(v))) return v;
  return "'" + v;
}

function countCells_(ss) {
  let cells = 0;
  for (const sh of ss.getSheets()) cells += sh.getMaxRows() * sh.getMaxColumns();
  return cells;
}

function getExistingIdSet(sheet) {
  const ids = new Set();
  const lastRow = sheet.getLastRow();
  if (lastRow <= 1) return ids;
  for (const row of sheet.getRange(2, 1, lastRow - 1, 1).getValues()) {
    const v = String(row[0] || "").trim();
    if (v) ids.add(v);
  }
  return ids;
}

function ensureRows(sheet, lastRowNeeded) {
  const extra = lastRowNeeded - sheet.getMaxRows();
  if (extra > 0) sheet.insertRowsAfter(sheet.getMaxRows(), extra);
}

// Output tabs are created in a fixed order at the front of the workbook
const OUTPUT_ORDER = ["START_HERE_for_AI", "LLM_Packet", "Current_State", "Weekly_Summary", "Daily_Summary", "Workouts", "Insights", "Data_Health", "My_Notes", "Events"];

function getOutputSheet(ss, name) {
  let sheet = ss.getSheetByName(name);
  if (!sheet) {
    let index = 0;
    for (const n of OUTPUT_ORDER) {
      if (n === name) break;
      if (ss.getSheetByName(n)) index++;
    }
    sheet = ss.insertSheet(name, index);
  }
  return sheet;
}

function writeTable(sheet, headers, rows, textColumns) {
  sheet.clearContents();
  sheet.getRange(1, 1, 1, headers.length).setValues([headers]).setFontWeight("bold");
  sheet.setFrozenRows(1);
  if (rows.length > 0) {
    ensureRows(sheet, rows.length + 1);
    for (const col of textColumns || []) sheet.getRange(2, col, rows.length, 1).setNumberFormat("@");
    sheet.getRange(2, 1, rows.length, headers.length).setValues(rows);
  }
}

function writeLines(sheet, lines, boldRows) {
  sheet.clearContents();
  if (!lines.length) return;
  ensureRows(sheet, lines.length);
  const range = sheet.getRange(1, 1, lines.length, 1);
  range.setNumberFormat("@");
  range.setValues(lines.map((l) => [l]));
  range.setWrap(true);
  sheet.setColumnWidth(1, 950);
  for (const r of boldRows || []) sheet.getRange(r, 1).setFontWeight("bold");
}

function jsonResponse(obj) {
  return ContentService.createTextOutput(JSON.stringify(obj)).setMimeType(ContentService.MimeType.JSON);
}

/* ============================== VALUE / TIME HELPERS ============================== */

function isBlank(v) {
  return v === undefined || v === null || v === "";
}

function asText(v) {
  if (v instanceof Date) return v.toISOString();
  return isBlank(v) ? "" : String(v);
}

function toNum(v) {
  if (isBlank(v)) return null;
  const n = Number(v);
  return isFinite(n) ? n : null;
}

function round(n, d) {
  return Number(Number(n).toFixed(d));
}

function mean(a) {
  return a.length ? a.reduce((x, y) => x + y, 0) / a.length : null;
}

function sd(a) {
  if (a.length < 2) return null;
  const m = mean(a);
  return Math.sqrt(a.reduce((s, x) => s + (x - m) * (x - m), 0) / (a.length - 1));
}

function quantile(a, q) {
  if (!a.length) return null;
  const s = a.slice().sort((x, y) => x - y);
  const pos = (s.length - 1) * q;
  const lo = Math.floor(pos);
  const hi = Math.ceil(pos);
  return s[lo] + (s[hi] - s[lo]) * (pos - lo);
}

function pearson(xs, ys) {
  const n = xs.length;
  if (n < 3) return null;
  const mx = mean(xs);
  const my = mean(ys);
  let sxy = 0, sxx = 0, syy = 0;
  for (let i = 0; i < n; i++) {
    sxy += (xs[i] - mx) * (ys[i] - my);
    sxx += (xs[i] - mx) ** 2;
    syy += (ys[i] - my) ** 2;
  }
  return sxx && syy ? sxy / Math.sqrt(sxx * syy) : null;
}

/** Timestamp -> epoch ms. Timestamps without a zone are read in the sheet's time zone. */
function toMillis(val, tz) {
  if (val instanceof Date) return val.getTime();
  if (typeof val === "number" && isFinite(val)) return val > 1e11 ? val : val * 1000;
  const s = String(isBlank(val) ? "" : val).trim();
  if (!s) return null;
  if (/^\d{10}$/.test(s)) return Number(s) * 1000;
  if (/^\d{13}$/.test(s)) return Number(s);
  if (/\d{2}:\d{2}/.test(s) && /(Z|[+-]\d{2}:?\d{2})$/i.test(s)) {
    const t = Date.parse(s);
    if (!isNaN(t)) return t;
  }
  const m = s.match(/^(\d{4}-\d{2}-\d{2})[T ](\d{2}):(\d{2})(?::(\d{2}))?/);
  if (m) {
    try {
      return Utilities.parseDate(`${m[1]} ${m[2]}:${m[3]}:${m[4] || "00"}`, tz, "yyyy-MM-dd HH:mm:ss").getTime();
    } catch (e) {
      return null;
    }
  }
  const t = Date.parse(s);
  return isNaN(t) ? null : t;
}

/**
 * Local date and clock time written in an ISO timestamp that carries its own offset
 * ("2026-03-01T23:15:00+06:00" -> {date: "2026-03-01", min: 1395}). The app writes every time in
 * the zone it was recorded in, so this is the wearer's clock even if the sheet's zone differs.
 * Returns null for anything else (callers then fall back to the sheet's time zone).
 */
function localClock(val) {
  const m = String(isBlank(val) ? "" : val).trim().match(/^(\d{4}-\d{2}-\d{2})T(\d{2}):(\d{2})(?::\d{2}(?:\.\d+)?)?(?:Z|[+-]\d{2}(?::?\d{2})?)$/i);
  return m ? { date: m[1], min: Number(m[2]) * 60 + Number(m[3]) } : null;
}

/** Minutes from local midnight of dayKey (negative = the evening before), using the row's own offset when it has one. */
function minutesFromMidnight(raw, ms, dayKey, tz) {
  const lc = localClock(raw);
  if (lc) return lc.min + 1440 * daysBetween(dayKey, lc.date);
  return (ms - midnightMs(dayKey, tz)) / 60000;
}

/** Local date an end time falls on (the wake-up day for sleep). */
function wakeDateKey(raw, ms, tz) {
  const lc = localClock(raw);
  return lc ? lc.date : dateKeyFromMillis(ms, tz);
}

function dateKeyFromMillis(ms, tz) {
  return Utilities.formatDate(new Date(ms), tz, "yyyy-MM-dd");
}

function normalizeDateKey(val, tz) {
  if (val instanceof Date) return Utilities.formatDate(val, tz, "yyyy-MM-dd");
  const s = String(isBlank(val) ? "" : val).trim();
  if (!s) return "";
  if (/^\d{4}-\d{2}-\d{2}$/.test(s)) return s;
  const ms = toMillis(s, tz);
  if (ms !== null) return dateKeyFromMillis(ms, tz);
  const m = s.match(/^(\d{4}-\d{2}-\d{2})/);
  return m ? m[1] : "";
}

function shiftDateKey(key, days) {
  const d = new Date(key + "T12:00:00Z");
  d.setUTCDate(d.getUTCDate() + days);
  return Utilities.formatDate(d, "UTC", "yyyy-MM-dd");
}

function daysBetween(a, b) {
  return Math.round((new Date(b + "T12:00:00Z") - new Date(a + "T12:00:00Z")) / 86400000);
}

function weekdayOf(key) {
  return new Date(key + "T12:00:00Z").getUTCDay();
}

function mondayOf(key) {
  return shiftDateKey(key, -((weekdayOf(key) + 6) % 7));
}

const midnightCache = {};
function midnightMs(dateKey, tz) {
  const k = dateKey + tz;
  if (!(k in midnightCache)) midnightCache[k] = Utilities.parseDate(dateKey + " 00:00:00", tz, "yyyy-MM-dd HH:mm:ss").getTime();
  return midnightCache[k];
}

/** Minutes relative to local midnight -> "HH:mm" (e.g. -30 -> "23:30") */
function clockText(min) {
  if (min === null || min === "" || isNaN(min)) return "";
  const m = ((Math.round(min) % 1440) + 1440) % 1440;
  return String(Math.floor(m / 60)).padStart(2, "0") + ":" + String(m % 60).padStart(2, "0");
}

function fmtMetric(m, v) {
  if (v === null || v === "" || v === undefined) return "";
  if (m.clock) return clockText(v);
  return String(round(v, m.dec));
}

function tag(details, name) {
  const m = String(details || "").match(new RegExp("\\b" + name + "=(\\d+(?:\\.\\d+)?)"));
  return m ? Number(m[1]) : null;
}

/**
 * Heart rate during a time window from [startMs, mean, n, max] samples (one per HR bucket):
 * n-weighted mean and the highest bucket max. Null if no bucket starts inside [s, e).
 */
function hrInWindow(samples, s, e) {
  let sum = 0, n = 0, max = -Infinity;
  for (const p of samples) {
    if (p[0] < s || p[0] >= e) continue; // a bucket starting at the end time is after the workout
    const w = p[2] || 1;
    sum += p[1] * w;
    n += w;
    max = Math.max(max, p[3] !== undefined && p[3] !== null ? p[3] : p[1]);
  }
  return n ? { avg: Math.round(sum / n), max: Math.round(max) } : null;
}

function workoutLabel(details) {
  return String(details || "")
    .replace(/;?\s*(avgHR|maxHR)=\d+(\.\d+)?/g, "")
    .replace(/ExerciseType_(\d+)/g, (match, code) => EXERCISE_TYPES[code] || match)
    .trim();
}

/* ============================== DE-DUPLICATION ============================== */

function hasSpan(r) {
  return r.s !== null && r.s !== undefined && r.e !== null && r.e !== undefined && r.e > r.s;
}

function addInterval(list, s, e) {
  for (let i = list.length - 1; i >= 0; i--) {
    const c = list[i];
    if (c[0] <= e && c[1] >= s) {
      s = Math.min(s, c[0]);
      e = Math.max(e, c[1]);
      list.splice(i, 1);
    }
  }
  list.push([s, e]);
}

/** For records of ONE source: share of each record to count so overlapping time isn't counted twice. */
function overlapFactors(records) {
  const factors = records.map(() => 1);
  const order = records
    .map((r, i) => i)
    .filter((i) => hasSpan(records[i]))
    .sort((a, b) => records[b].e - records[b].s - (records[a].e - records[a].s));
  const covered = [];
  for (const i of order) {
    const r = records[i];
    let overlap = 0;
    for (const c of covered) overlap += Math.max(0, Math.min(r.e, c[1]) - Math.max(r.s, c[0]));
    factors[i] = Math.max(0, 1 - overlap / (r.e - r.s));
    addInterval(covered, r.s, r.e);
  }
  return factors;
}

function sumWithOverlap(records, field) {
  const f = overlapFactors(records);
  return records.reduce((t, r, i) => t + (r[field] || 0) * f[i], 0);
}

/** Picks a source: first preference-list match (best score among ties), else best score overall. */
function pickSource(sources, score) {
  if (!sources.length) return null;
  const best = (list) => list.reduce((a, b) => (score(b) > score(a) ? b : a));
  for (const p of trustedSources) {
    const c = sources.filter((s) => s.toLowerCase().indexOf(p) >= 0);
    if (c.length) return best(c);
  }
  return best(sources);
}

/** For daily totals: the preferred source, unless it has less than half of the biggest source's total. */
function pickPrimary(bySource) {
  const keys = Object.keys(bySource);
  let s = pickSource(keys, (k) => bySource[k]);
  if (s === null) return null;
  const top = keys.reduce((a, b) => (bySource[b] > bySource[a] ? b : a));
  if (bySource[s] < 0.5 * bySource[top]) s = top;
  return { source: s, value: bySource[s] };
}

function dedupeWorkouts(list) {
  const sorted = list.slice().sort((a, b) => (b.minutes || 0) - (a.minutes || 0));
  const kept = [];
  for (const w of sorted) {
    if (hasSpan(w)) {
      const dup = kept.some((k) => {
        if (!hasSpan(k)) return false;
        const ov = Math.max(0, Math.min(k.e, w.e) - Math.max(k.s, w.s));
        return ov >= 0.5 * Math.min(k.e - k.s, w.e - w.s);
      });
      if (dup) continue;
    }
    kept.push(w);
  }
  return kept.sort((a, b) => (a.s || 0) - (b.s || 0));
}

/* ============================== PROFILE & EVENTS ============================== */

const PROFILE_TEMPLATE = [
  ["Age", "", "Years. Used for heart-rate zones."],
  ["Sex", "", "Affects what's normal for HR, body fat, calories."],
  ["Height_cm", "", "Used for BMI."],
  ["Main_goal", "", "e.g. lose fat, sleep better, run a 10k, manage blood pressure"],
  ["Step_goal", "", "e.g. 8000"],
  ["Sleep_goal_hrs", "", "e.g. 7.5"],
  ["Target_weight_kg", "", ""],
  ["Max_HR", "", "Only if you know it from a test; otherwise estimated from age."],
  ["Conditions", "", "Diagnosed conditions, injuries, anything a doctor told you to watch."],
  ["Medications", "", "Include dose if you like. Beta-blockers etc. change heart-rate data."],
  ["Supplements", "", ""],
  ["Device", "", "e.g. smartwatch on left wrist; phone also counts steps"],
  ["Routine", "", "Work hours, shift work, usual bedtime, commute"],
  ["Diet", "", "e.g. vegetarian, intermittent fasting, typical meals"],
  ["Caffeine_alcohol_smoking", "", ""],
  ["Recent_tests", "", "Blood pressure, HbA1c, cholesterol, vitamin D... with dates"],
  ["What_I_want_help_with", "", "What you want an AI to focus on"],
  ["Trust_first", "", "Only if several apps record the same thing: the one to believe, e.g. Fitbit. Empty = the one with the most data."],
];

function ensureTemplates(ss) {
  if (!ss.getSheetByName("My_Notes")) {
    const sh = getOutputSheet(ss, "My_Notes");
    sh.getRange(1, 1, 1, 3).setValues([["Key", "Value", "What to write"]]).setFontWeight("bold");
    sh.getRange(2, 1, PROFILE_TEMPLATE.length, 3).setValues(PROFILE_TEMPLATE);
    sh.setFrozenRows(1);
    sh.setColumnWidth(1, 200);
    sh.setColumnWidth(2, 350);
    sh.setColumnWidth(3, 450);
  }
  if (!ss.getSheetByName("Events")) {
    const sh = getOutputSheet(ss, "Events");
    sh.getRange(1, 1, 1, 4).setValues([["Date", "End_Date", "Type", "Description"]]).setFontWeight("bold");
    sh.getRange(1, 1).setNote(
      "One row per event. Date = start (yyyy-mm-dd). End_Date optional for multi-day events.\n" +
        "Type e.g.: Illness, Travel, Fasting, Medication change, Injury, Stress, Alcohol, Not wearing watch, Training block.\n" +
        "These are shown next to the matching days so an AI can explain unusual data."
    );
    sh.setFrozenRows(1);
    sh.setColumnWidth(4, 500);
  }
}

function readProfile(ss) {
  trustedSources = PREFERRED_SOURCES;
  const p = { rows: [], age: null, sex: "", heightCm: null, stepGoal: null, sleepGoal: null, targetWeight: null, hrMax: null, hrMaxEstimated: false };
  const sh = ss.getSheetByName("My_Notes");
  if (sh && sh.getLastRow() > 1) {
    for (const [k, v] of sh.getRange(2, 1, sh.getLastRow() - 1, 2).getValues()) {
      const key = String(k || "").trim();
      const val = String(v === null || v === undefined ? "" : v).trim();
      if (!key || !val) continue;
      const lk = key.toLowerCase();
      if (lk === "trust_first") {
        // A setting, not a fact about the person: kept out of what the AI reads as "about me"
        trustedSources = val.toLowerCase().split(",").map((s) => s.trim()).filter(Boolean).concat(PREFERRED_SOURCES);
        continue;
      }
      p.rows.push([key, val]);
      const num = parseFloat(val);
      if (lk === "age" && isFinite(num)) p.age = num;
      else if (lk === "sex") p.sex = val;
      else if (lk === "height_cm" && isFinite(num)) p.heightCm = num;
      else if (lk === "step_goal" && isFinite(num)) p.stepGoal = num;
      else if (lk === "sleep_goal_hrs" && isFinite(num)) p.sleepGoal = num;
      else if (lk === "target_weight_kg" && isFinite(num)) p.targetWeight = num;
      else if (lk === "max_hr" && isFinite(num)) p.hrMax = num;
    }
  }
  if (!p.hrMax && p.age) {
    p.hrMax = Math.round(208 - 0.7 * p.age); // Tanaka formula
    p.hrMaxEstimated = true;
  }
  return p;
}

function readEvents(ss, tz) {
  const sh = ss.getSheetByName("Events");
  const out = [];
  if (!sh || sh.getLastRow() <= 1) return out;
  for (const [d, e, type, desc] of sh.getRange(2, 1, sh.getLastRow() - 1, 4).getValues()) {
    const start = normalizeDateKey(d, tz);
    if (!start) continue;
    const end = normalizeDateKey(e, tz) || start;
    const text = [String(type || "").trim(), String(desc || "").trim()].filter(Boolean).join(": ");
    if (text) out.push({ start, end: end < start ? start : end, text });
  }
  return out.sort((a, b) => (a.start < b.start ? -1 : 1));
}

function eventsOn(events, d) {
  return events.filter((ev) => ev.start <= d && d <= ev.end).map((ev) => ev.text);
}

/* ============================== LOAD RAW DATA -> DAYS ============================== */

const CUMULATIVE_KEYS = ["steps", "dist", "activeKcal", "totalKcal", "nutrition", "water", "azm"];
const VITAL_KEYS = { HeartRate: "hr", RestingHeartRate: "rhr", HRV_RMSSD: "hrv", SpO2: "spo2", RespiratoryRate: "respRate", SkinTemperature: "skinTemp", ReadinessScore: "readiness", StressScore: "stress" };

function loadDays(ss, tz, today, profile) {
  const byDate = {};
  const sourceStats = {}; // tab -> source -> {rows, first, last, lastMs}

  const ensureDay = (d) => {
    if (!byDate[d]) {
      const cum = {};
      for (const k of CUMULATIVE_KEYS) cum[k] = {};
      byDate[d] = {
        cum, sleep: {},
        vit: {}, // key -> source -> {sum, n, min, max, hours, hoursCompact}
        hrSamples: [],
        weight: null, weightMs: -Infinity, bodyFat: null, bodyFatMs: -Infinity,
        workouts: [],
      };
    }
    return byDate[d];
  };
  const pushCum = (day, key, source, rec) => (day.cum[key][source] = day.cum[key][source] || []).push(rec);

  const readTab = (tabName, handler) => {
    const sheet = ss.getSheetByName(tabName);
    if (!sheet || sheet.getLastRow() <= 1) return;
    const stats = (sourceStats[tabName] = sourceStats[tabName] || {});
    const data = sheet.getRange(2, 1, sheet.getLastRow() - 1, HEADERS.length).getValues();
    for (const row of data) {
      if (String(row[0] || "").indexOf("hr|live|") === 0) continue; // legacy live samples (app 1.0.0) duplicate the buckets
      const s = toMillis(row[2], tz);
      const e = toMillis(row[3], tz);
      let date = normalizeDateKey(row[1], tz);
      if (!date && localClock(row[2])) date = localClock(row[2]).date;
      if (!date && s !== null) date = dateKeyFromMillis(s, tz);
      const source = String(row[8] || "unknown").trim() || "unknown";
      const st = (stats[source] = stats[source] || { rows: 0, first: "", last: "", lastMs: 0, dates: new Set() });
      st.rows++;
      const statDate = tabName === "Sleep" && e !== null ? wakeDateKey(row[3], e, tz) : date; // sleep counts on wake-up day
      if (statDate) st.dates.add(statDate);
      if (statDate && (!st.first || statDate < st.first)) st.first = statDate;
      if (statDate && statDate > st.last) st.last = statDate;
      const t = Math.max(e || 0, s || 0);
      if (t > st.lastMs && t <= Date.now() + 3600000) st.lastMs = t;
      handler({
        id: String(row[0] || ""), date, s, e, source, sRaw: row[2], eRaw: row[3],
        metric: String(row[4] || "").trim(),
        num: toNum(row[5]),
        details: String(row[7] || "").trim(),
      });
    }
  };

  readTab("Activity", (r) => {
    if (!r.date) return;
    const day = ensureDay(r.date);
    const key = { Steps: "steps", Distance: "dist", ActiveCalories: "activeKcal", TotalCalories: "totalKcal", ActiveZoneMinutes: "azm" }[r.metric];
    if (key && r.num !== null) {
      pushCum(day, key, r.source, { s: r.s, e: r.e, v: r.num });
    } else if (r.metric === "ExerciseSession") {
      let minutes = r.num;
      if (minutes === null && hasSpan(r)) minutes = (r.e - r.s) / 60000;
      day.workouts.push({
        date: r.date, s: r.s, e: r.e, minutes, source: r.source,
        startClock: localClock(r.sRaw) ? localClock(r.sRaw).min : null,
        label: workoutLabel(r.details) || "Workout",
        avgHr: tag(r.details, "avgHR"), maxHr: tag(r.details, "maxHR"),
      });
    }
  });

  readTab("Sleep", (r) => {
    if (r.metric !== "SleepSession" || r.num === null) return;
    const date = r.e !== null ? wakeDateKey(r.eRaw, r.e, tz) : r.date; // sleep belongs to the wake-up day
    if (!date) return;
    const awake = tag(r.details, "awake") || 0;
    const asleepTag = tag(r.details, "asleep");
    ensureDay(date);
    (byDate[date].sleep[r.source] = byDate[date].sleep[r.source] || []).push({
      s: r.s, e: r.e,
      bedMin: r.s !== null ? minutesFromMidnight(r.sRaw, r.s, date, tz) : null, // relative to wake day's midnight
      wakeMin: r.e !== null ? minutesFromMidnight(r.eRaw, r.e, date, tz) : null,
      asleep: asleepTag !== null ? asleepTag : Math.max(0, r.num - awake),
      deep: tag(r.details, "deep") || 0,
      rem: tag(r.details, "rem") || 0,
      awake,
      score: tag(r.details, "score"),
    });
  });

  readTab("Vitals", (r) => {
    if (!r.date || r.num === null) return;
    const key = VITAL_KEYS[r.metric];
    if (!key) return;
    const day = ensureDay(r.date);
    const bucket = (day.vit[key] = day.vit[key] || {});
    const v = (bucket[r.source] = bucket[r.source] || { sum: 0, n: 0, min: Infinity, max: -Infinity, hours: new Set(), hoursCompact: 0 });
    if (key === "hr") {
      const w = tag(r.details, "n") || 1;
      v.sum += r.num * w;
      v.n += w;
      const lo = tag(r.details, "min");
      const hi = tag(r.details, "max");
      v.min = Math.min(v.min, lo !== null ? lo : r.num);
      v.max = Math.max(v.max, hi !== null ? hi : r.num);
      if (r.id.indexOf("hrday|") === 0) {
        v.hoursCompact = Math.max(v.hoursCompact, tag(r.details, "hours") || 0);
      } else if (r.s !== null) {
        day.hrSamples.push([r.s, r.num, w, hi !== null ? hi : r.num]);
        const h = Math.floor(minutesFromMidnight(r.sRaw, r.s, r.date, tz) / 60);
        if (h >= 0 && h < 24) v.hours.add(h);
      }
    } else {
      v.sum += r.num;
      v.n++;
    }
  });

  readTab("BodyMeasurements", (r) => {
    if (!r.date || r.num === null) return;
    const day = ensureDay(r.date);
    const t = r.s !== null ? r.s : r.e !== null ? r.e : 0;
    if (r.metric === "Weight" && t >= day.weightMs) {
      day.weight = r.num;
      day.weightMs = t;
    } else if (r.metric === "BodyFat" && t >= day.bodyFatMs) {
      day.bodyFat = r.num;
      day.bodyFatMs = t;
    }
  });

  readTab("Nutrition", (r) => {
    if (!r.date || r.num === null) return;
    const day = ensureDay(r.date);
    if (r.metric === "Nutrition") pushCum(day, "nutrition", r.source, { s: r.s, e: r.e, v: r.num });
    else if (r.metric === "Hydration") pushCum(day, "water", r.source, { s: r.s, e: r.e, v: r.num });
  });

  const allWorkouts = [];
  const dates = Object.keys(byDate).filter((d) => /^\d{4}-\d{2}-\d{2}$/.test(d) && d <= today).sort().reverse();

  const days = dates.map((d) => {
    const x = byDate[d];
    const used = [];
    const picked = {};

    const resolve = (key, label) => {
      const totals = {};
      for (const [src, recs] of Object.entries(x.cum[key])) totals[src] = sumWithOverlap(recs, "v");
      const pick = pickPrimary(totals);
      if (!pick) return null;
      picked[key] = pick.source;
      if (Object.keys(totals).length > 1) used.push(`${label}: ${pick.source}`);
      return pick.value;
    };

    const steps = resolve("steps", "steps");
    const dist = resolve("dist", "distance");
    const active = resolve("activeKcal", "active kcal");
    const total = resolve("totalKcal", "total kcal");
    const nutrition = resolve("nutrition", "nutrition");
    const water = resolve("water", "water");
    const azmRaw = resolve("azm", "AZM");

    // Sleep: one source per night; main session = longest one (gives bedtime / wake time)
    let sleep = null;
    let mainSession = null;
    const sleepTotals = {};
    const bySrc = {};
    for (const [src, recs] of Object.entries(x.sleep)) {
      bySrc[src] = {
        asleep: sumWithOverlap(recs, "asleep"),
        deep: sumWithOverlap(recs, "deep"),
        rem: sumWithOverlap(recs, "rem"),
        awake: sumWithOverlap(recs, "awake"),
      };
      sleepTotals[src] = bySrc[src].asleep;
    }
    const sp = pickPrimary(sleepTotals);
    if (sp) {
      sleep = bySrc[sp.source];
      if (Object.keys(sleepTotals).length > 1) used.push(`sleep: ${sp.source}`);
      for (const rec of x.sleep[sp.source]) {
        if (hasSpan(rec) && (!mainSession || rec.e - rec.s > mainSession.e - mainSession.s)) mainSession = rec;
      }
    }

    // Vitals: one source per metric per day (preference list, then most readings)
    const vital = (key) => {
      const bucket = x.vit[key];
      if (!bucket) return null;
      const src = pickSource(Object.keys(bucket), (k) => bucket[k].n);
      if (src === null || !bucket[src].n) return null;
      if (Object.keys(bucket).length > 1 && (key === "hr" || key === "rhr")) used.push(`${key === "hr" ? "heart rate" : "resting HR"}: ${src}`);
      return bucket[src];
    };
    const hrV = vital("hr");
    const avgOf = (key, dec) => {
      const v = vital(key);
      return v ? round(v.sum / v.n, dec) : "";
    };

    // Workouts: de-duplicated, enriched with heart rate and distance from the same time window
    const workouts = dedupeWorkouts(x.workouts).map((w) => {
      if (hasSpan(w) && w.avgHr === null && x.hrSamples.length) {
        const hr = hrInWindow(x.hrSamples, w.s, w.e);
        if (hr) {
          w.avgHr = hr.avg;
          w.maxHr = hr.max;
        }
      }
      if (hasSpan(w) && picked.dist) {
        let km = 0;
        for (const rec of x.cum.dist[picked.dist]) {
          if (!hasSpan(rec)) continue;
          const ov = Math.max(0, Math.min(rec.e, w.e) - Math.max(rec.s, w.s));
          km += (rec.v * ov) / (rec.e - rec.s) / 1000;
        }
        w.distKm = km > 0.05 ? round(km, 2) : "";
      }
      w.intensity = "";
      if (w.avgHr && profile.hrMax) {
        const pct = w.avgHr / profile.hrMax;
        w.intensity = pct < 0.57 ? "very light" : pct < 0.64 ? "light" : pct < 0.77 ? "moderate" : pct < 0.96 ? "vigorous" : "near max";
      }
      allWorkouts.push(w);
      return w;
    });
    const exerciseMinutes = workouts.reduce((s, w) => s + (w.minutes || 0), 0);
    const hasActivity = steps !== null || hrV !== null || workouts.length > 0;
    const hrCoverage = hrV ? Math.max(hrV.hours.size, hrV.hoursCompact) : 0;

    const r = {
      date: d,
      weekday: WEEKDAYS[weekdayOf(d)],
      isToday: d === today,
      steps: steps !== null ? Math.round(steps) : "",
      distKm: dist !== null ? round(dist / 1000, 2) : "",
      activeKcal: active !== null ? Math.round(active) : "",
      totalKcal: total !== null ? Math.round(total) : "",
      exerciseMin: hasActivity ? Math.round(exerciseMinutes) : "",
      asleepHrs: sleep && sleep.asleep > 0 ? round(sleep.asleep / 60, 2) : "",
      deepMin: sleep && sleep.deep > 0 ? Math.round(sleep.deep) : "",
      remMin: sleep && sleep.rem > 0 ? Math.round(sleep.rem) : "",
      awakeMin: sleep && sleep.awake > 0 ? Math.round(sleep.awake) : "",
      sleepEff: sleep && sleep.asleep > 0 ? round((100 * sleep.asleep) / (sleep.asleep + sleep.awake), 1) : "",
      bedtime: mainSession ? mainSession.bedMin : "", // minutes from midnight of wake day (negative = before midnight)
      wakeTime: mainSession ? mainSession.wakeMin : "",
      minHr: hrV && isFinite(hrV.min) ? Math.round(hrV.min) : "",
      avgHr: hrV ? Math.round(hrV.sum / hrV.n) : "",
      maxHr: hrV && isFinite(hrV.max) ? Math.round(hrV.max) : "",
      rhr: avgOf("rhr", 0),
      hrv: avgOf("hrv", 1),
      spo2: avgOf("spo2", 1),
      respRate: avgOf("respRate", 1),
      skinTemp: avgOf("skinTemp", 2),
      readiness: avgOf("readiness", 0),
      stress: avgOf("stress", 0),
      sleepScore: mainSession && mainSession.score !== null ? mainSession.score : "",
      azm: azmRaw !== null ? Math.round(azmRaw) : "",
      weight: x.weight !== null ? round(x.weight, 1) : "",
      bodyFat: x.bodyFat !== null ? round(x.bodyFat, 1) : "",
      nutrition: nutrition !== null && nutrition > 0 ? Math.round(nutrition) : "",
      water: water !== null && water > 0 ? Math.round(water) : "",
      hrCoverage: hrCoverage > 0 ? hrCoverage : "",
      workoutsText: workouts.map((w) => `${w.label} (${w.minutes !== null ? Math.round(w.minutes) + "m" : "?"}${w.avgHr ? ", " + w.avgHr + " bpm" : ""})`).join("; "),
      workoutCount: workouts.length,
      sourcesUsed: used.join("; "),
      events: "",
    };
    applyQualityFlags(r);
    return r;
  });

  return { days, workouts: allWorkouts.sort((a, b) => (b.date < a.date ? -1 : b.date > a.date ? 1 : (b.s || 0) - (a.s || 0))), sourceStats };
}

/** Flags values that look like sync errors. Flagged values stay visible but are excluded from averages. */
function applyQualityFlags(r) {
  const flags = [];
  const bad = new Set();
  const has = (k) => r[k] !== "" && r[k] !== null;
  const markSleep = () => ["asleepHrs", "deepMin", "remMin", "sleepEff", "bedtime", "wakeTime"].forEach((k) => bad.add(k));

  if (r.isToday) flags.push("partial day (today, still syncing)");
  if (has("steps") && has("distKm") && r.steps > 1000 && r.distKm > 0) {
    const stride = (r.distKm * 1000) / r.steps;
    if (stride < 0.3 || stride > 1.3) {
      flags.push(`steps and distance disagree (${stride.toFixed(2)} m/step)`);
      bad.add("steps");
      bad.add("distKm");
    }
  }
  if (has("totalKcal") && r.totalKcal > 5000) {
    flags.push("total calories implausibly high");
    bad.add("totalKcal");
  }
  if (has("totalKcal") && r.totalKcal < 1000 && !r.isToday) {
    flags.push("total calories implausibly low (incomplete day?)");
    bad.add("totalKcal");
  }
  if (has("activeKcal") && has("steps") && r.steps > 10000 && r.activeKcal < r.steps * 0.015) {
    flags.push("active calories low for step count");
    bad.add("activeKcal");
  }
  if (has("asleepHrs") && r.asleepHrs < 3) {
    flags.push("very short sleep (nap only, or night not fully synced?)");
    markSleep();
  }
  if (has("asleepHrs") && r.asleepHrs > 14) {
    flags.push("very long sleep (possible double count)");
    markSleep();
  }
  if (has("rhr") && (r.rhr < 30 || r.rhr > 110)) {
    flags.push("resting HR out of plausible range");
    bad.add("rhr");
  }
  if (has("spo2") && r.spo2 < 80) {
    flags.push("SpO2 reading implausibly low (sensor error?)");
    bad.add("spo2");
  }
  if (has("hrCoverage") && r.hrCoverage < 12 && !r.isToday) {
    flags.push(`watch worn only ~${r.hrCoverage}h (activity likely under-counted)`);
    if (r.hrCoverage < 6) ["steps", "distKm", "activeKcal", "totalKcal", "exerciseMin", "avgHr"].forEach((k) => bad.add(k));
  }
  if (r.workoutsText && /ExerciseType_\d+/.test(r.workoutsText)) flags.push("unrecognised workout type code");

  r.flags = flags;
  r.bad = bad;
}

function usable(d, key) {
  const v = d[key];
  return v !== "" && v !== null && v !== undefined && isFinite(Number(v)) && !d.bad.has(key);
}

function valuesOf(slice, key) {
  return slice.filter((d) => usable(d, key)).map((d) => Number(d[key]));
}

/* ============================== STATS ============================== */

function computeStats(days, today) {
  const full = days.filter((d) => d.date < today);
  const since = (n) => full.filter((d) => d.date >= shiftDateKey(today, -n));
  const w7 = since(7), w30 = since(30), w90 = since(90), w365 = since(365);
  // Baseline = the 90 days BEFORE the last week, so "this week" is compared with your usual, not with itself
  const baseline = full.filter((d) => d.date < shiftDateKey(today, -7) && d.date >= shiftDateKey(today, -97));
  const todayRow = days.find((d) => d.date === today);

  return METRICS.map((m) => {
    const v7 = valuesOf(w7, m.key);
    const vb = valuesOf(baseline, m.key);
    let last = null;
    for (const d of full) {
      if (usable(d, m.key) && (m.clock || Number(d[m.key]) > 0)) {
        last = { val: Number(d[m.key]), date: d.date };
        break;
      }
    }
    const st = {
      m,
      last: last ? last.val : null,
      lastDate: last ? last.date : "",
      avg7: mean(v7),
      avg30: mean(valuesOf(w30, m.key)),
      avg90: mean(valuesOf(w90, m.key)),
      avg365: mean(valuesOf(w365, m.key)),
      base: mean(vb),
      baseSd: sd(vb),
      p10: quantile(vb, 0.1),
      p90: quantile(vb, 0.9),
      n7: v7.length,
      nBase: vb.length,
      n30: valuesOf(w30, m.key).length,
      today: todayRow && todayRow[m.key] !== "" && !(m.clock) ? todayRow[m.key] : "",
      unusual: false,
      direction: 0,
      status: "",
    };

    if (st.n7 === 0) st.status = "no data in the last 7 days";
    else if (st.n7 < 3) st.status = "too few recent days to judge";
    else if (st.nBase < 14 || !st.baseSd) st.status = "still learning your normal (need ~3 weeks of history)";
    else {
      const diff = st.avg7 - st.base;
      const z = diff / (st.baseSd / Math.sqrt(st.n7));
      st.z = z;
      if (Math.abs(z) >= 2 && Math.abs(diff) >= 0.5 * st.baseSd && Math.abs(diff) >= (m.minDiff || 0)) {
        st.unusual = true;
        st.direction = diff > 0 ? 1 : -1;
        const word = m.clock ? (diff > 0 ? "later" : "earlier") : diff > 0 ? "higher" : "lower";
        const amount = m.clock
          ? `${Math.round(Math.abs(diff))} min`
          : st.base
          ? `${diff > 0 ? "+" : ""}${((100 * diff) / Math.abs(st.base)).toFixed(0)}%`
          : "";
        const judgement = m.better === 0 ? "" : diff * m.better > 0 ? ", in the good direction" : ", in the worse direction";
        st.status = `UNUSUAL: ${word} than your normal (${amount}${judgement})`;
      } else {
        st.status = "within your normal range";
      }
    }
    return st;
  });
}

function computeWeeks(days, today) {
  const byWeek = {};
  for (const d of days) (byWeek[mondayOf(d.date)] = byWeek[mondayOf(d.date)] || []).push(d);
  const thisMonday = mondayOf(today);
  return Object.keys(byWeek)
    .sort()
    .reverse()
    .slice(0, 53)
    .map((wk) => {
      const ds = byWeek[wk].filter((d) => !d.isToday);
      const avg = (k, dec) => {
        const v = valuesOf(ds, k);
        return v.length ? round(mean(v), dec) : "";
      };
      const beds = valuesOf(ds, "bedtime");
      const evs = Array.from(new Set(ds.map((d) => d.events).filter(Boolean))).join("; ");
      return {
        week: wk,
        status: wk === thisMonday ? "in progress" : "complete",
        daysWithData: ds.filter((d) => d.steps !== "" || d.asleepHrs !== "" || d.rhr !== "").length,
        steps: avg("steps", 0),
        distKm: avg("distKm", 2),
        activeKcal: avg("activeKcal", 0),
        exerciseMin: valuesOf(ds, "exerciseMin").reduce((a, b) => a + b, 0),
        azm: valuesOf(ds, "azm").length ? valuesOf(ds, "azm").reduce((a, b) => a + b, 0) : "",
        sleepScore: avg("sleepScore", 0),
        readiness: avg("readiness", 0),
        workouts: ds.reduce((s, d) => s + d.workoutCount, 0),
        asleepHrs: avg("asleepHrs", 2),
        sleepEff: avg("sleepEff", 1),
        bedtime: beds.length ? clockText(mean(beds)) : "",
        bedtimeSd: beds.length >= 3 ? Math.round(sd(beds)) : "",
        rhr: avg("rhr", 1),
        hrv: avg("hrv", 1),
        weight: avg("weight", 1),
        flagged: ds.filter((d) => d.flags.length).length,
        events: evs,
      };
    });
}

/* ============================== INSIGHTS ============================== */

const PAIRS = [
  { x: "asleepHrs", y: "rhr", lag: 0, xt: "you slept longer", yt: "resting heart rate that day" },
  { x: "asleepHrs", y: "hrv", lag: 0, xt: "you slept longer", yt: "HRV that day" },
  { x: "bedtime", y: "asleepHrs", lag: 0, xt: "you went to bed later", yt: "total sleep" },
  { x: "bedtime", y: "hrv", lag: 0, xt: "you went to bed later", yt: "HRV" },
  { x: "bedtime", y: "rhr", lag: 0, xt: "you went to bed later", yt: "resting heart rate" },
  { x: "steps", y: "asleepHrs", lag: 1, xt: "you walked more during the day", yt: "sleep that night" },
  { x: "steps", y: "deepMin", lag: 1, xt: "you walked more during the day", yt: "deep sleep that night" },
  { x: "exerciseMin", y: "asleepHrs", lag: 1, xt: "you exercised more", yt: "sleep that night" },
  { x: "exerciseMin", y: "rhr", lag: 1, xt: "you exercised more", yt: "resting heart rate the next day" },
  { x: "exerciseMin", y: "hrv", lag: 1, xt: "you exercised more", yt: "HRV the next day" },
  { x: "nutrition", y: "weight", lag: 1, xt: "you logged more food", yt: "weight the next morning" },
  { x: "water", y: "rhr", lag: 0, xt: "you logged more water", yt: "resting heart rate" },
  { x: "azm", y: "sleepScore", lag: 1, xt: "you had more Active Zone Minutes", yt: "sleep score that night" },
  { x: "bedtime", y: "sleepScore", lag: 0, xt: "you went to bed later", yt: "sleep score" },
  { x: "asleepHrs", y: "readiness", lag: 0, xt: "you slept longer", yt: "readiness score" },
];

function computeInsights(days, today, profile) {
  const full = days.filter((d) => d.date < today);
  const map = Object.fromEntries(full.map((d) => [d.date, d]));
  const window = full.filter((d) => d.date >= shiftDateKey(today, -180));

  // Pairs involving a metric this person's devices never record (e.g. Readiness) are left out
  const hasAny = (k) => full.some((d) => usable(d, k));
  const correlations = PAIRS.filter((p) => hasAny(p.x) && hasAny(p.y)).map((p) => {
    const xs = [], ys = [];
    for (const d of window) {
      const xd = p.lag ? map[shiftDateKey(d.date, -p.lag)] : d;
      if (!xd || !usable(xd, p.x) || !usable(d, p.y)) continue;
      if ((p.x === "exerciseMin" || p.x === "azm") && xd.hrCoverage === "") continue;
      xs.push(Number(xd[p.x]));
      ys.push(Number(d[p.y]));
    }
    const r = xs.length >= 20 ? pearson(xs, ys) : null;
    const a = r === null ? 0 : Math.abs(r);
    const strength = r === null ? "not enough data" : a >= 0.5 ? "strong" : a >= 0.3 ? "moderate" : a >= 0.15 ? "weak" : "none";
    const text =
      r === null
        ? `Not enough paired days yet (${xs.length}/20).`
        : a < 0.15
        ? `No clear link between ${METRIC_BY_KEY[p.x].label.toLowerCase()} and ${p.yt}.`
        : `${a < 0.3 ? "Slight tendency: when" : "When"} ${p.xt}, ${p.yt} tended to be ${r > 0 ? "higher" : "lower"}.`;
    return { pair: `${METRIC_BY_KEY[p.x].label}${p.lag ? " (day before)" : ""} -> ${METRIC_BY_KEY[p.y].label}`, n: xs.length, r: r === null ? "" : round(r, 2), strength, text };
  });

  // Weekday pattern, last 90 full days
  const last90 = full.filter((d) => d.date >= shiftDateKey(today, -90));
  const weekday = [1, 2, 3, 4, 5, 6, 0].map((wd) => {
    const ds = last90.filter((d) => weekdayOf(d.date) === wd);
    const av = (k, dec) => {
      const v = valuesOf(ds, k);
      return v.length ? round(mean(v), dec) : "";
    };
    const beds = valuesOf(ds, "bedtime");
    return [WEEKDAYS[wd], av("steps", 0), av("asleepHrs", 2), beds.length ? clockText(mean(beds)) : "", av("rhr", 1), av("exerciseMin", 0)];
  });

  // Streaks and records
  const stepGoal = profile.stepGoal || 8000;
  const sleepGoal = profile.sleepGoal || 7;
  const streak = (test) => {
    let n = 0;
    for (const d of full) {
      if (test(d)) n++;
      else break;
    }
    return n;
  };
  const best = (k, maxDays) => {
    let b = null;
    for (const d of full.filter((x) => x.date >= shiftDateKey(today, -maxDays))) if (usable(d, k) && (!b || Number(d[k]) > Number(b[k]))) b = d;
    return b;
  };
  const records = [];
  records.push([`Current streak: days with ${stepGoal}+ steps${profile.stepGoal ? "" : " (default goal; set Step_goal in My_Notes)"}`, streak((d) => usable(d, "steps") && d.steps >= stepGoal)]);
  records.push([`Current streak: nights with ${sleepGoal}+ h sleep${profile.sleepGoal ? "" : " (default goal; set Sleep_goal_hrs in My_Notes)"}`, streak((d) => usable(d, "asleepHrs") && d.asleepHrs >= sleepGoal)]);
  const bs = best("steps", 365);
  if (bs) records.push(["Most steps in a day (last year)", `${bs.steps} on ${bs.date}`]);
  const bh = best("hrv", 365);
  if (bh) records.push(["Highest HRV (last year)", `${bh.hrv} ms on ${bh.date}`]);
  const ex = full.filter((d) => d.workoutCount > 0);
  if (ex.length) records.push(["Most recent workout", ex[0].date + ": " + ex[0].workoutsText]);

  return { correlations, weekday, records };
}

/* ============================== DATA HEALTH ============================== */

function computeDataHealth(ss, sourceStats, tz) {
  const props = PropertiesService.getScriptProperties();
  const lastSync = Number(props.getProperty("lastSyncAt") || 0);
  const sources = [];
  for (const [tab, bySrc] of Object.entries(sourceStats)) {
    for (const [src, st] of Object.entries(bySrc)) {
      sources.push({
        tab, source: src, rows: st.rows, first: st.first, last: st.last, daysWithData: st.dates.size,
        regular: st.first && st.dates.size >= 7 && st.dates.size / (daysBetween(st.first, st.last) + 1) >= 0.6,
        daysSinceLast: st.last ? daysBetween(st.last, Utilities.formatDate(new Date(), tz, "yyyy-MM-dd")) : "",
        lastRecord: st.lastMs ? Utilities.formatDate(new Date(st.lastMs), tz, "yyyy-MM-dd HH:mm") : "",
        hoursSince: st.lastMs ? Math.round((Date.now() - st.lastMs) / 3600000) : "",
      });
    }
  }
  const cells = countCells_(ss);
  const warnings = [];
  const hoursSinceSync = lastSync ? (Date.now() - lastSync) / 3600000 : null;
  if (hoursSinceSync !== null && hoursSinceSync > STALE_AFTER_HOURS) {
    warnings.push(`No new data received for ${Math.round(hoursSinceSync)} hours. Recent days may be missing, not inactive.`);
  }
  // Tab level: when did the LIVE phone-app feed (not imported takeout history) last deliver anything?
  const todayKey = Utilities.formatDate(new Date(), tz, "yyyy-MM-dd");
  const liveLast = {};
  for (const s of sources) {
    if (s.source.indexOf("takeout:") === 0 || !s.last) continue;
    if (!liveLast[s.tab] || s.last > liveLast[s.tab]) liveLast[s.tab] = s.last;
  }
  for (const [tab, last] of Object.entries(liveLast)) {
    const gap = daysBetween(last, todayKey);
    if (gap > 2 && ["Activity", "Sleep", "Vitals"].indexOf(tab) >= 0) {
      warnings.push(`The phone app hasn't delivered any new ${tab} data since ${last} (${gap} days). Days after that come only from imported history, or are missing.`);
    }
  }
  // Source level: only sources that normally send daily AND stopped recently (older ones are treated as retired devices)
  for (const s of sources) {
    if (s.regular && s.source.indexOf("takeout:") !== 0 && s.daysSinceLast !== "" && s.daysSinceLast > 2 && s.daysSinceLast <= 14 && liveLast[s.tab] !== s.last) {
      warnings.push(`${s.source} (${s.tab}) usually sends data daily but has sent nothing for ${s.daysSinceLast} days.`);
    }
  }
  if (cells > 7000000) warnings.push(`Spreadsheet is at ${Math.round(cells / 100000)}% of Google's 10M-cell limit.`);
  return {
    lastSync: lastSync ? Utilities.formatDate(new Date(lastSync), tz, "yyyy-MM-dd HH:mm") : "unknown",
    lastInserted: props.getProperty("lastSyncInserted") || "",
    hoursSinceSync,
    cells,
    sources: sources.sort((a, b) => (a.tab + a.source < b.tab + b.source ? -1 : 1)),
    warnings,
  };
}

/* ============================== BRIEF ============================== */

function buildBrief(ctx) {
  const { days, today, stats, profile, events, insights, health } = ctx;
  const S = Object.fromEntries(stats.map((s) => [s.m.key, s]));
  const full = days.filter((d) => d.date < today);
  const lines = [];

  if (!days.length) return ["No data has been synced yet."];

  const n30 = full.filter((d) => d.date >= shiftDateKey(today, -30) && (d.steps !== "" || d.asleepHrs !== "" || d.rhr !== "")).length;
  lines.push(`Data covers ${days[days.length - 1].date} to ${days[0].date}. ${n30} of the last 30 days have data. Last sync received: ${health.lastSync}.`);
  for (const w of health.warnings) lines.push("WARNING: " + w);

  // Who
  const who = [];
  if (profile.age) who.push(`${profile.age} years old`);
  if (profile.sex) who.push(profile.sex);
  if (profile.heightCm) who.push(`${profile.heightCm} cm`);
  const w = S.weight;
  const curW = w.avg7 !== null ? w.avg7 : w.last;
  if (profile.heightCm && curW) who.push(`BMI ${round(curW / Math.pow(profile.heightCm / 100, 2), 1)}`);
  lines.push(who.length ? `Person: ${who.join(", ")}. See My_Notes for goals, conditions and medication.` : "Person: My_Notes is empty. Ask the user for age, sex, height, goals, conditions and medication before giving advice.");

  // What's unusual this week
  const unusual = stats.filter((s) => s.unusual && s.m.key !== "hrCoverage");
  if (unusual.length) {
    lines.push("Unusual this week (last 7 days vs the 90 days before):");
    for (const s of unusual.sort((a, b) => Math.abs(b.z) - Math.abs(a.z))) {
      lines.push(`  - ${s.m.label}: ${fmtMetric(s.m, s.avg7)}${s.m.clock ? "" : " " + s.m.unit} vs usual ${fmtMetric(s.m, s.base)}, ${s.status.replace("UNUSUAL: ", "")}.`);
    }
  } else {
    lines.push("Nothing stands out as unusual this week compared with the previous 90 days.");
  }

  // Core snapshot
  const snap = (key, extra) => {
    const s = S[key];
    if (s.avg7 === null) return null;
    const range = s.p10 !== null && s.p90 !== null ? ` (your normal: ${fmtMetric(s.m, s.p10)} to ${fmtMetric(s.m, s.p90)})` : "";
    return `${s.m.label}: ${fmtMetric(s.m, s.avg7)}${s.m.clock ? "" : " " + s.m.unit}${range}${extra || ""}`;
  };
  const snapshot = [
    snap("steps"),
    snap("asleepHrs"),
    snap("bedtime", S.wakeTime.avg7 !== null ? `, waking ${clockText(S.wakeTime.avg7)}` : ""),
    snap("sleepEff"),
    snap("sleepScore"),
    snap("rhr"),
    snap("hrv"),
    snap("respRate"),
    snap("readiness"),
    snap("spo2"),
  ].filter(Boolean);
  if (snapshot.length) {
    lines.push("Last 7 days on average:");
    snapshot.forEach((s) => lines.push("  - " + s));
  }

  // Sleep regularity
  const beds7 = valuesOf(full.filter((d) => d.date >= shiftDateKey(today, -7)), "bedtime");
  if (beds7.length >= 4) {
    const v = Math.round(sd(beds7));
    lines.push(`Bedtime varied by about ±${v} min this week${v > 60 ? " (irregular; consistent timing usually improves sleep quality)" : ""}.`);
  }

  // Exercise vs WHO guideline
  const ex7 = valuesOf(full.filter((d) => d.date >= shiftDateKey(today, -7)), "exerciseMin").reduce((a, b) => a + b, 0);
  const wk7 = full.filter((d) => d.date >= shiftDateKey(today, -7)).reduce((s, d) => s + d.workoutCount, 0);
  const azm7v = valuesOf(full.filter((d) => d.date >= shiftDateKey(today, -7)), "azm");
  if (azm7v.length >= 4) {
    const azm7 = Math.round(azm7v.reduce((a, b) => a + b, 0));
    lines.push(`Active Zone Minutes last 7 days: ${azm7} (target 150/week; cardio and peak minutes count double), ${azm7 >= 150 ? "target met" : Math.round((100 * azm7) / 150) + "% of target"}.`);
  }
  lines.push(`Logged exercise last 7 days: ${Math.round(ex7)} min across ${wk7} workout(s). WHO guideline: 150 to 300 min moderate (or 75 to 150 vigorous) per week, plus strength work twice a week. Walking that isn't logged as a workout isn't counted here.`);

  // Goals
  const last7 = full.filter((d) => d.date >= shiftDateKey(today, -7));
  if (profile.stepGoal) lines.push(`Step goal (${profile.stepGoal}) met on ${last7.filter((d) => usable(d, "steps") && d.steps >= profile.stepGoal).length} of the last 7 days.`);
  if (profile.sleepGoal) lines.push(`Sleep goal (${profile.sleepGoal} h) met on ${last7.filter((d) => usable(d, "asleepHrs") && d.asleepHrs >= profile.sleepGoal).length} of the last 7 nights.`);

  // Weight trend
  const wNow = mean(valuesOf(full.filter((d) => d.date >= shiftDateKey(today, -7)), "weight"));
  const wThen = mean(valuesOf(full.filter((d) => d.date < shiftDateKey(today, -28) && d.date >= shiftDateKey(today, -35)), "weight"));
  if (wNow !== null && wThen !== null) {
    const rate = (wNow - wThen) / 4;
    lines.push(`Weight trend (weekly averages): ${round(wNow, 1)} kg now vs ${round(wThen, 1)} kg four weeks ago (${rate >= 0 ? "+" : ""}${rate.toFixed(2)} kg/week)${profile.targetWeight ? `; target ${profile.targetWeight} kg` : ""}.`);
  } else if (wNow !== null) {
    lines.push(`Weight: ${round(wNow, 1)} kg (7-day average). Weigh in regularly for a trend.`);
  }

  // Recovery / strain signal
  const r = S.rhr, h = S.hrv;
  if (r.base !== null && r.baseSd) {
    const recent = full.slice(0, 3).filter((d) => usable(d, "rhr"));
    const elevated = recent.length >= 2 && recent.slice(0, 2).every((d) => d.rhr >= r.base + Math.max(3, 1.5 * r.baseSd));
    const hrvLow = h.base !== null && h.baseSd ? full.slice(0, 2).filter((d) => usable(d, "hrv")).every((d) => d.hrv <= h.base - h.baseSd) : false;
    const up = (key, amt) => {
      const st = S[key];
      if (st.base === null) return false;
      const recentV = full.slice(0, 2).filter((d) => usable(d, key));
      return recentV.length > 0 && recentV.every((d) => d[key] >= st.base + amt);
    };
    const extras = [hrvLow ? "HRV is below normal" : "", up("respRate", 1) ? "breathing rate is up" : "", up("skinTemp", 0.5) ? "skin temperature is up" : ""].filter(Boolean);
    if (elevated) {
      lines.push(`SIGNAL: resting heart rate has been clearly above normal for 2+ days${extras.length ? " and " + extras.join(", ") : ""}. This pattern often shows up with illness, poor sleep, stress, alcohol, dehydration or hard training. Worth easing off and watching; see a doctor if you feel unwell.`);
    }
  }

  // Events
  const recentEvents = events.filter((e) => e.end >= shiftDateKey(today, -14));
  if (recentEvents.length) lines.push("Recent events: " + recentEvents.map((e) => `${e.start}${e.end !== e.start ? " to " + e.end : ""} ${e.text}`).join("; ") + ".");

  // Personal patterns
  const strong = insights.correlations.filter((c) => c.strength === "strong" || c.strength === "moderate");
  if (strong.length) {
    lines.push("Personal patterns (last 6 months; correlation, not proof):");
    strong.slice(0, 4).forEach((c) => lines.push(`  - ${c.text} (r=${c.r}, ${c.n} days)`));
  }

  const flagged = full.filter((d) => d.date >= shiftDateKey(today, -30) && d.flags.length).length;
  if (flagged) lines.push(`${flagged} of the last 30 days have data-quality flags (see Daily_Summary). Those values are excluded from averages.`);

  return lines;
}

/* ============================== WRITERS ============================== */

function writeDaily(ss, days) {
  const headers = [
    "Date", "Weekday", "Status", "Steps", "Distance_km", "ActiveCalories_kcal", "TotalCalories_kcal",
    "Exercise_min", "ActiveZone_min", "Workouts", "Asleep_hrs", "Bedtime", "WakeTime", "SleepEfficiency_pct", "SleepScore",
    "DeepSleep_min", "REMSleep_min", "Awake_min", "RestingHR_bpm", "AvgHR_bpm", "MinHR_bpm", "MaxHR_bpm",
    "HRV_ms", "SpO2_pct", "BreathingRate", "SkinTemp_C", "Readiness", "StressScore", "Weight_kg", "BodyFat_pct", "Nutrition_kcal", "Water_mL", "HR_Coverage_hrs",
    "Events", "Data_Flags", "Sources_Used",
  ];
  const rows = days.map((r) => [
    r.date, r.weekday, r.isToday ? "partial (today)" : "complete",
    r.steps, r.distKm, r.activeKcal, r.totalKcal, r.exerciseMin, r.azm, r.workoutsText,
    r.asleepHrs, clockText(r.bedtime), clockText(r.wakeTime), r.sleepEff, r.sleepScore,
    r.deepMin, r.remMin, r.awakeMin, r.rhr, r.avgHr, r.minHr, r.maxHr,
    r.hrv, r.spo2, r.respRate, r.skinTemp, r.readiness, r.stress, r.weight, r.bodyFat, r.nutrition, r.water, r.hrCoverage,
    r.events, r.flags.join("; "), r.sourcesUsed,
  ]);
  writeTable(getOutputSheet(ss, "Daily_Summary"), headers, rows, [1, 12, 13]);
}

function writeWorkouts(ss, workouts, tz) {
  tz = tz || ss.getSpreadsheetTimeZone();
  const headers = ["Date", "Start", "Type", "Duration_min", "Avg_HR_bpm", "Max_HR_bpm", "Intensity", "Distance_km", "Source"];
  const rows = workouts.map((w) => [
    w.date,
    w.startClock !== null && w.startClock !== undefined ? clockText(w.startClock) : w.s !== null ? Utilities.formatDate(new Date(w.s), tz, "HH:mm") : "",
    w.label,
    w.minutes !== null ? Math.round(w.minutes) : "",
    w.avgHr || "", w.maxHr || "", w.intensity || "", w.distKm || "", w.source,
  ]);
  writeTable(getOutputSheet(ss, "Workouts"), headers, rows, [1, 2]);
}

function writeCurrentState(ss, stats) {
  const headers = ["Metric", "Unit", "Last_Full_Day", "Last_Full_Day_Date", "Avg_7d", "Avg_30d", "Avg_90d", "Avg_365d", "Your_Normal_Range", "Status_This_Week", "Days_With_Data_30d", "Today_So_Far"];
  // Metrics with no data at all (e.g. a score your watch does not make) are left out
  const rows = stats.filter((s) => s.last !== null || s.avg365 !== null || s.today !== "").map((s) => [
    s.m.label, s.m.clock ? "time" : s.m.unit,
    fmtMetric(s.m, s.last), s.lastDate,
    fmtMetric(s.m, s.avg7), fmtMetric(s.m, s.avg30), fmtMetric(s.m, s.avg90), fmtMetric(s.m, s.avg365),
    s.p10 !== null ? `${fmtMetric(s.m, s.p10)} to ${fmtMetric(s.m, s.p90)}` : "",
    s.status, s.n30, s.today === "" ? "" : fmtMetric(s.m, s.today),
  ]);
  writeTable(getOutputSheet(ss, "Current_State"), headers, rows, [3, 4, 5, 6, 7, 8, 9, 12]);
}

function writeWeekly(ss, weeks) {
  const headers = ["Week_Starting", "Status", "Days_With_Data", "Steps_avg", "Distance_km_avg", "ActiveKcal_avg", "Exercise_min_total", "ActiveZone_min_total", "Workouts", "Sleep_hrs_avg", "SleepEff_pct_avg", "SleepScore_avg", "Bedtime_avg", "Bedtime_variability_min", "RestingHR_avg", "HRV_avg", "Readiness_avg", "Weight_kg_avg", "Flagged_days", "Events"];
  const rows = weeks.map((w) => [w.week, w.status, w.daysWithData, w.steps, w.distKm, w.activeKcal, w.exerciseMin, w.azm, w.workouts, w.asleepHrs, w.sleepEff, w.sleepScore, w.bedtime, w.bedtimeSd, w.rhr, w.hrv, w.readiness, w.weight, w.flagged, w.events]);
  writeTable(getOutputSheet(ss, "Weekly_Summary"), headers, rows, [1, 13]);
}

function writeInsights(ss, ins) {
  const sh = getOutputSheet(ss, "Insights");
  sh.clearContents();
  const blocks = [
    ["PERSONAL PATTERNS (last 180 days; correlation is not causation; needs 20+ paired days)", ["Pair", "Days", "r", "Strength", "Plain_English"], ins.correlations.map((c) => [c.pair, c.n, c.r, c.strength, c.text])],
    ["WEEKDAY PATTERN (last 90 days)", ["Weekday", "Steps_avg", "Sleep_hrs_avg", "Bedtime_avg", "RestingHR_avg", "Exercise_min_avg"], ins.weekday],
    ["STREAKS & RECORDS", ["Item", "Value"], ins.records],
  ];
  let row = 1;
  for (const [title, headers, rows] of blocks) {
    ensureRows(sh, row + rows.length + 3);
    sh.getRange(row, 1).setValue(title).setFontWeight("bold");
    sh.getRange(row + 1, 1, 1, headers.length).setValues([headers]).setFontWeight("bold");
    if (rows.length) {
      sh.getRange(row + 2, 1, rows.length, headers.length).setNumberFormat("@");
      sh.getRange(row + 2, 1, rows.length, headers.length).setValues(rows.map((r) => r.map((v) => (v === null ? "" : String(v)))));
    }
    row += rows.length + 4;
  }
}

function writeDataHealth(ss, h) {
  const sh = getOutputSheet(ss, "Data_Health");
  const headers = ["Tab", "Source", "Rows", "Days_With_Data", "First_Date", "Last_Date", "Days_Since_Last", "Last_Timed_Record"];
  writeTable(sh, headers, h.sources.map((s) => [s.tab, s.source, s.rows, s.daysWithData, s.first, s.last, s.daysSinceLast, s.lastRecord]), [5, 6, 8]);
  const r = h.sources.length + 3;
  ensureRows(sh, r + 4 + h.warnings.length);
  const info = [
    ["Last sync received", h.lastSync],
    ["Rows inserted in last sync", h.lastInserted],
    ["Spreadsheet size", `${h.cells.toLocaleString()} cells of 10,000,000 (${((100 * h.cells) / 1e7).toFixed(1)}%)`],
  ].concat(h.warnings.map((w) => ["WARNING", w]));
  sh.getRange(r, 1, info.length, 2).setNumberFormat("@");
  sh.getRange(r, 1, info.length, 2).setValues(info);
}

function writeStartHere(ss, brief, tz) {
  const now = Utilities.formatDate(new Date(), tz, "yyyy-MM-dd HH:mm");
  const lines = [
    "START HERE: personal health data for AI assistants",
    `Last rebuilt ${now} (${tz}). Consumer wearable data, not medical measurements.`,
    "",
    "QUICK BRIEF (auto-generated)",
    ...brief,
    "",
    "HOW TO USE THIS WITH AN AI",
    "Easiest: copy the single cell in LLM_Packet and paste it into the chat. It contains this brief, your notes, events, and the key tables.",
    "Suggested prompt: \"Here is my health data. Read the rules at the top first. Act as a careful, evidence-based health coach. 1) Summarise how I'm doing vs MY OWN normal, 2) point out trends over weeks, not single days, 3) suggest 2-3 specific, realistic changes tied to my goals, 4) tell me what you can't conclude from this data, and 5) flag anything that deserves a doctor's opinion rather than guessing. Ask me questions if context is missing.\"",
    "",
    "TABS",
    "LLM_Packet: everything below in one cell, sized for pasting into an AI chat.",
    "Current_State: each metric's last full day, 7/30/90/365-day averages, your normal range (10th to 90th percentile of the prior 90 days) and whether this week is unusual for you.",
    "Weekly_Summary: one row per week (Monday start), newest first. Best place to see trends.",
    "Daily_Summary: one row per day, newest first. Today is partial.",
    "Workouts: each workout with heart rate, intensity (from % of max HR) and distance where available.",
    "Insights: correlations in YOUR data, weekday habits, streaks and records.",
    "Data_Health: when each app last sent data. Check this before trusting recent days.",
    "My_Notes / Events: written by the user. Read them; they explain a lot.",
    "Activity, Sleep, Vitals, BodyMeasurements, Nutrition: raw records (very large; usually not needed).",
    "",
    "HOW THE NUMBERS ARE BUILT",
    `When several apps record the same metric on the same day, one source is used: ${trustedSources.length ? "in this order of preference: " + trustedSources.join(" > ") + ", then the most complete (a preferred source with less than half of the biggest total is skipped that day)" : "the most complete one"}. Sources_Used shows the choice. Overlapping records from one app aren't counted twice. Sources starting "takeout:" are history imported from a Google Health export.`,
    "Sleep belongs to the date you woke up. Bedtime/WakeTime come from the longest sleep session. Sleep efficiency = time asleep / time in bed.",
    "\"Unusual\" means the 7-day average is statistically outside your own previous 90 days (about 2 standard errors and at least half a standard deviation away).",
    "HR_Coverage_hrs = hours of the day with heart-rate data, a proxy for how long the watch was worn. Low coverage means steps/calories are under-counted.",
    "Data_Flags mark values that look like sync errors. Flagged values are shown but excluded from all averages, ranges and patterns.",
    "Blank means no data, not zero. Exercise_min only counts sessions logged as workouts.",
    "",
    "UNITS: distance km; energy kcal; sleep hours (stages minutes); heart rate bpm; HRV ms (RMSSD); SpO2 %; weight kg; water mL; times are 24-hour local time.",
  ];
  const bold = [1, 4, 5 + brief.length + 1, 5 + brief.length + 5].concat([lines.indexOf("HOW THE NUMBERS ARE BUILT") + 1]);
  writeLines(getOutputSheet(ss, "START_HERE_for_AI"), lines, bold);
}

/* ============================== LLM PACKET ============================== */

function mdTable(headers, rows) {
  const esc = (v) => String(v === null || v === undefined ? "" : v).replace(/\|/g, "/").replace(/\n/g, " ");
  return ["| " + headers.join(" | ") + " |", "|" + headers.map(() => "---").join("|") + "|"].concat(rows.map((r) => "| " + r.map(esc).join(" | ") + " |")).join("\n");
}

function buildPacket(ctx) {
  const { days, today, stats, weeks, profile, events, insights, health, brief, workouts, tz } = ctx;
  const now = Utilities.formatDate(new Date(), tz, "yyyy-MM-dd HH:mm");

  const build = (nDays, nWeeks) => {
    const parts = [];
    parts.push(`# My health data (generated ${now}, time zone ${tz})`);
    parts.push(
      "## Rules for reading this\n" +
        "- Consumer wearable data (not medical-grade). Judge trends over weeks against MY OWN normal, not single days or population averages.\n" +
        "- Today is a partial day. Blank = no data, not zero. Flagged values are probable sync errors and are excluded from averages.\n" +
        "- Sleep is dated by wake-up day. Exercise minutes only include logged workouts.\n" +
        "- Use the events and notes to explain anomalies. Don't diagnose; say when something deserves a doctor.\n" +
        "- If important context is missing (age, goals, conditions), ask me."
    );
    parts.push("## About me (my notes)\n" + (profile.rows.length ? profile.rows.map(([k, v]) => `- ${k}: ${v}`).join("\n") : "- (not filled in yet)") + (profile.hrMax ? `\n- Max HR used for zones: ${profile.hrMax}${profile.hrMaxEstimated ? " (estimated from age)" : ""}` : ""));
    parts.push("## Brief\n" + brief.join("\n"));
    parts.push(
      "## Current state\n" +
        mdTable(
          ["Metric", "Unit", "Last full day", "7d avg", "30d avg", "90d avg", "My normal range", "This week"],
          stats.filter((s) => s.n30 > 0 || s.avg90 !== null).map((s) => [s.m.label, s.m.clock ? "time" : s.m.unit, fmtMetric(s.m, s.last), fmtMetric(s.m, s.avg7), fmtMetric(s.m, s.avg30), fmtMetric(s.m, s.avg90), s.p10 !== null ? `${fmtMetric(s.m, s.p10)} to ${fmtMetric(s.m, s.p90)}` : "", s.status])
        )
    );
    parts.push(
      `## Weekly (last ${Math.min(nWeeks, weeks.length)} weeks, newest first)\n` +
        mdTable(["Week of", "Days", "Steps", "AZM total", "Exercise min", "Workouts", "Sleep h", "Sleep score", "Bedtime", "Bedtime ±min", "RHR", "HRV", "Readiness", "Weight", "Events"], weeks.slice(0, nWeeks).map((w) => [w.week + (w.status === "in progress" ? "*" : ""), w.daysWithData, w.steps, w.azm, w.exerciseMin, w.workouts, w.asleepHrs, w.sleepScore, w.bedtime, w.bedtimeSd, w.rhr, w.hrv, w.readiness, w.weight, w.events]))
    );
    parts.push(
      `## Daily (last ${nDays} days, newest first)\n` +
        mdTable(["Date", "Day", "Steps", "AZM", "Exercise", "Sleep h", "Bed", "Wake", "Sleep score", "RHR", "HRV", "Breathing", "Skin °C", "Readiness", "Weight", "Events", "Flags"], days.slice(0, nDays).map((d) => [d.date, d.weekday, d.steps, d.azm, d.workoutsText || d.exerciseMin, d.asleepHrs, clockText(d.bedtime), clockText(d.wakeTime), d.sleepScore, d.rhr, d.hrv, d.respRate, d.skinTemp, d.readiness, d.weight, d.events, d.flags.join("; ")]))
    );
    const recentW = workouts.filter((w) => w.date >= shiftDateKey(today, -28));
    if (recentW.length) {
      parts.push("## Workouts (last 4 weeks)\n" + mdTable(["Date", "Type", "Min", "Avg HR", "Max HR", "Intensity", "km"], recentW.map((w) => [w.date, w.label, w.minutes !== null ? Math.round(w.minutes) : "", w.avgHr || "", w.maxHr || "", w.intensity, w.distKm || ""])));
    }
    const ev = events.filter((e) => e.end >= shiftDateKey(today, -90));
    parts.push("## Events (last 90 days)\n" + (ev.length ? ev.map((e) => `- ${e.start}${e.end !== e.start ? " to " + e.end : ""}: ${e.text}`).join("\n") : "- (none logged)"));
    parts.push(
      "## Personal patterns (correlations, last 180 days)\n" +
        insights.correlations.filter((c) => c.r !== "").map((c) => `- ${c.pair}: r=${c.r} (${c.strength}, ${c.n} days). ${c.text}`).join("\n") +
        "\n\nWeekday averages (last 90 days):\n" +
        mdTable(["Day", "Steps", "Sleep h", "Bedtime", "RHR", "Exercise min"], insights.weekday) +
        "\n\n" +
        insights.records.map(([k, v]) => `- ${k}: ${v}`).join("\n")
    );
    parts.push("## Data health\n" + `- Last sync: ${health.lastSync}\n` + (health.warnings.length ? health.warnings.map((w) => "- WARNING: " + w).join("\n") : "- No sync problems detected."));
    return parts.join("\n\n");
  };

  for (const [nd, nw] of [[28, 26], [21, 16], [14, 12], [10, 8], [7, 4]]) {
    const p = build(nd, nw);
    if (p.length <= CELL_CHAR_LIMIT) return p;
  }
  return build(7, 4).slice(0, CELL_CHAR_LIMIT);
}

function writePacket(ss, packet) {
  const sh = getOutputSheet(ss, "LLM_Packet");
  sh.clearContents();
  sh.getRange(1, 1).setNumberFormat("@");
  sh.getRange(1, 1).setValue(packet);
  sh.getRange(1, 1).setWrap(true);
  sh.setColumnWidth(1, 1000);
  sh.getRange(2, 1).setValue(`(${packet.length.toLocaleString()} characters. Click cell A1, copy, and paste into any AI chat. Or File -> Download -> .tsv/.csv while on this tab.)`);
}

/* ============================== HEART-RATE COMPACTION ============================== */

/**
 * Per-sample heart rate is by far the biggest data. Samples older than COMPACT_HR_AFTER_DAYS are
 * rolled up into one row per day per source (average, min, max, sample count, hours covered).
 * Before rolling up, each workout from those days gets its average/max HR written into its Details,
 * so nothing used by the summaries is lost. Re-sent old samples are ignored afterwards.
 */
function compactOldHeartRate(ss, force) {
  const sheet = ss.getSheetByName("Vitals");
  if (!sheet || sheet.getLastRow() <= 1) return 0;
  const n = sheet.getLastRow() - 1;
  if (!force && n < COMPACT_HR_WHEN_ROWS_OVER) return 0;

  const tz = ss.getSpreadsheetTimeZone();
  const today = Utilities.formatDate(new Date(), tz, "yyyy-MM-dd");
  const cutoff = shiftDateKey(today, -COMPACT_HR_AFTER_DAYS);
  const data = sheet.getRange(2, 1, n, HEADERS.length).getValues();

  const keep = [];
  const groups = {};
  const samplesByDate = {};
  let hrRowsOld = 0;
  let liveDropped = 0;

  for (const row of data) {
    const s = toMillis(row[2], tz);
    let date = normalizeDateKey(row[1], tz);
    if (!date && localClock(row[2])) date = localClock(row[2]).date;
    if (!date && s !== null) date = dateKeyFromMillis(s, tz);
    if (String(row[4]).trim() !== "HeartRate" || !date || date >= cutoff) {
      keep.push(row);
      continue;
    }
    if (String(row[0]).indexOf("hr|live|") === 0) {
      liveDropped++; // old legacy live samples: summaries ignore them and the buckets hold the same data
      continue;
    }
    const v = toNum(row[5]);
    if (v === null) continue;
    hrRowsOld++;
    const source = String(row[8] || "unknown").trim() || "unknown";
    const key = date + "|" + source;
    const g = (groups[key] = groups[key] || { date, source, n: 0, sum: 0, min: Infinity, max: -Infinity, hours: new Set(), hoursPrev: 0 });
    const details = String(row[7] || "");
    const w = tag(details, "n") || 1;
    g.n += w;
    g.sum += v * w;
    g.min = Math.min(g.min, tag(details, "min") !== null ? tag(details, "min") : v);
    g.max = Math.max(g.max, tag(details, "max") !== null ? tag(details, "max") : v);
    if (String(row[0]).indexOf("hrday|") === 0) {
      g.hoursPrev = Math.max(g.hoursPrev, tag(details, "hours") || 0);
    } else if (s !== null) {
      const h = Math.floor(minutesFromMidnight(row[2], s, date, tz) / 60);
      if (h >= 0 && h < 24) g.hours.add(h);
      const hi = tag(details, "max");
      (samplesByDate[date] = samplesByDate[date] || []).push([s, v, w, hi !== null ? hi : v]);
    }
  }

  const aggRows = Object.values(groups).map((g) => [
    `hrday|${g.date}|${g.source}`, g.date, "", "", "HeartRate", round(g.sum / g.n, 1), "bpm",
    `min=${Math.round(g.min)}; max=${Math.round(g.max)}; n=${g.n}; hours=${Math.max(g.hours.size, g.hoursPrev)}`, g.source,
  ]);
  const removed = hrRowsOld + liveDropped - aggRows.length;
  if (removed <= 0) return 0;

  enrichWorkoutsWithHr(ss, tz, samplesByDate);

  // Write the compacted rows first, then remove only the leftover rows below them.
  // If the write fails, the old rows are still there (nothing is cleared before it).
  const out = keep.concat(aggRows);
  sheet.getRange(2, 1, out.length, TEXT_COLUMNS).setNumberFormat("@");
  sheet.getRange(2, 1, out.length, HEADERS.length).setValues(out);
  const leftover = n - out.length;
  if (leftover > 0) {
    sheet.getRange(2 + out.length, 1, leftover, HEADERS.length).clearContent();
    sheet.deleteRows(2 + out.length, leftover); // frees the cells, not just the values
  }
  return removed;
}

function enrichWorkoutsWithHr(ss, tz, samplesByDate) {
  const sheet = ss.getSheetByName("Activity");
  if (!sheet || sheet.getLastRow() <= 1) return;
  const n = sheet.getLastRow() - 1;
  const data = sheet.getRange(2, 1, n, HEADERS.length).getValues();
  let changed = false;
  const details = data.map((row) => {
    let det = String(row[7] || "");
    if (String(row[4]).trim() !== "ExerciseSession" || /avgHR=/.test(det)) return [det];
    const date = normalizeDateKey(row[1], tz);
    const s = toMillis(row[2], tz);
    const e = toMillis(row[3], tz);
    const samples = samplesByDate[date];
    if (!samples || s === null || e === null) return [det];
    const hr = hrInWindow(samples, s, e);
    if (!hr) return [det];
    changed = true;
    det = (det ? det + "; " : "") + `avgHR=${hr.avg}; maxHR=${hr.max}`;
    return [det];
  });
  if (changed) sheet.getRange(2, 8, n, 1).setValues(details);
}
