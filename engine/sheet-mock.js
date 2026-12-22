// In-memory stand-in for the Apps Script services that Code.gs uses.
// Shared by the Node tests (tests/gas) and the phone app (QuickJS, see engine/phone.js), so the summary code
// in Code.gs runs the same way in both. Plain ES2020, no Node or browser APIs: time zones come from a
// pluggable provider (Intl in Node, a table of offsets built by the app from java.time on the phone).
var SheetMock = (function () {
  "use strict";

  const pad = (n, w) => String(n).padStart(w || 2, "0");

  /**
   * zones: { offsetMs(ms, tz) } returning the zone's UTC offset at that instant in ms; throws for an unknown zone.
   */
  function makeUtilities(zones, uuid) {
    function parts(ms, tz) {
      const d = new Date(ms + zones.offsetMs(ms, tz));
      return { y: d.getUTCFullYear(), M: d.getUTCMonth() + 1, d: d.getUTCDate(), H: d.getUTCHours(), m: d.getUTCMinutes(), s: d.getUTCSeconds() };
    }
    return {
      formatDate(date, tz, fmt) {
        const ms = date.getTime();
        const p = parts(ms, tz);
        return fmt.replace(/yyyy|MM|dd|HH|mm|ss|Z/g, (t) => {
          switch (t) {
            case "yyyy": return pad(p.y, 4);
            case "MM": return pad(p.M);
            case "dd": return pad(p.d);
            case "HH": return pad(p.H);
            case "mm": return pad(p.m);
            case "ss": return pad(p.s);
            case "Z": {
              const off = Math.round(zones.offsetMs(ms, tz) / 60000);
              const a = Math.abs(off);
              return (off < 0 ? "-" : "+") + pad(Math.floor(a / 60)) + pad(a % 60);
            }
          }
        });
      },
      parseDate(str, tz, fmt) {
        if (fmt !== "yyyy-MM-dd HH:mm:ss") throw new Error("parseDate: unsupported format " + fmt);
        const m = String(str).match(/^(\d{4})-(\d{2})-(\d{2}) (\d{2}):(\d{2}):(\d{2})$/);
        if (!m) throw new Error("Unparseable date: " + str);
        const guess = Date.UTC(+m[1], +m[2] - 1, +m[3], +m[4], +m[5], +m[6]);
        let t = guess - zones.offsetMs(guess, tz);
        t = guess - zones.offsetMs(t, tz);
        return new Date(t);
      },
      getUuid() {
        return uuid();
      },
    };
  }

  /** Zone provider from tables: { "<tz>": { base: offsetMin, starts: [ms...], offsets: [min...] } }. UTC is built in. */
  function tableZones(tables) {
    const UTC = { UTC: 1, GMT: 1, "Etc/UTC": 1, "Etc/GMT": 1 };
    return {
      offsetMs(ms, tz) {
        if (UTC[tz]) return 0;
        const t = tables[tz];
        if (!t) throw new Error("Invalid argument: timeZone " + tz);
        const s = t.starts;
        let lo = 0, hi = s.length - 1, idx = -1;
        while (lo <= hi) {
          const mid = (lo + hi) >> 1;
          if (s[mid] <= ms) { idx = mid; lo = mid + 1; } else hi = mid - 1;
        }
        return (idx < 0 ? t.base : t.offsets[idx]) * 60000;
      },
    };
  }

  /* ---------------- spreadsheet ---------------- */
  class Range {
    constructor(sheet, r, c, nr, nc) {
      if (!(r >= 1 && c >= 1 && nr >= 1 && nc >= 1)) throw new Error(`Bad range (${r},${c},${nr},${nc})`);
      if (r + nr - 1 > sheet.maxRows) throw new Error(`Range rows ${r}..${r + nr - 1} exceed max rows ${sheet.maxRows} on ${sheet.name}`);
      if (c + nc - 1 > sheet.maxCols) sheet.maxCols = c + nc - 1; // Sheets grows columns on write
      this.sheet = sheet; this.r = r; this.c = c; this.nr = nr; this.nc = nc;
    }
    getValues() {
      const out = [];
      for (let i = 0; i < this.nr; i++) {
        const row = this.sheet.rows[this.r - 1 + i] || [];
        const o = [];
        for (let j = 0; j < this.nc; j++) {
          const v = row[this.c - 1 + j];
          o.push(v === undefined || v === null ? "" : v);
        }
        out.push(o);
      }
      return out;
    }
    getValue() {
      return this.getValues()[0][0];
    }
    setValues(vals) {
      const ss = this.sheet.ss;
      if (ss.fault && ss.fault.sheet === this.sheet.name && ss.fault.op === "setValues") {
        ss.fault = null;
        throw new Error("Injected fault: service error during setValues");
      }
      if (!Array.isArray(vals) || vals.length !== this.nr) throw new Error(`setValues: ${vals.length} rows given, range has ${this.nr}`);
      for (let i = 0; i < this.nr; i++) {
        if (vals[i].length !== this.nc) throw new Error(`setValues: row has ${vals[i].length} columns, range has ${this.nc}`);
        for (let j = 0; j < this.nc; j++) this.sheet.put(this.r - 1 + i, this.c - 1 + j, vals[i][j]);
      }
      this.sheet.trim();
      return this;
    }
    setValue(v) {
      for (let i = 0; i < this.nr; i++) for (let j = 0; j < this.nc; j++) this.sheet.put(this.r - 1 + i, this.c - 1 + j, v);
      this.sheet.trim();
      return this;
    }
    setNumberFormat(f) {
      for (let i = 0; i < this.nr; i++) {
        const fr = (this.sheet.fmt[this.r - 1 + i] = this.sheet.fmt[this.r - 1 + i] || []);
        for (let j = 0; j < this.nc; j++) fr[this.c - 1 + j] = f;
      }
      return this;
    }
    clearContent() {
      for (let i = 0; i < this.nr; i++) {
        const row = this.sheet.rows[this.r - 1 + i];
        if (row) for (let j = 0; j < this.nc; j++) row[this.c - 1 + j] = undefined;
      }
      this.sheet.trim();
      return this;
    }
    setFontWeight(w) {
      if (this.r === 1 && w === "bold") this.sheet.meta.boldHeader = true;
      return this;
    }
    setWrap(on) {
      if (on) this.sheet.meta.wrap = true;
      return this;
    }
    setNote() { return this; }
  }

  class Sheet {
    constructor(ss, name, maxRows, maxCols) {
      this.ss = ss; this.name = name;
      this.maxRows = maxRows || 1000;
      this.maxCols = maxCols || 26;
      this.rows = []; // dense up to the last row with content
      this.fmt = [];
      this.meta = {}; // display hints for the phone: frozen, boldHeader, wrap, colWidths
    }
    put(r, c, v) {
      const f = (this.fmt[r] || [])[c];
      if (typeof v === "string" && f !== "@" && v.trim() !== "" && isFinite(Number(v))) v = Number(v);
      while (this.rows.length <= r) this.rows.push([]);
      this.rows[r][c] = v;
    }
    trim() {
      while (this.rows.length) {
        const last = this.rows[this.rows.length - 1];
        if (last.some((v) => v !== undefined && v !== null && v !== "")) break;
        this.rows.pop();
      }
    }
    getName() { return this.name; }
    getLastRow() { return this.rows.length; }
    getLastColumn() {
      let m = 0;
      for (const row of this.rows) for (let j = row.length - 1; j >= m; j--) if (row[j] !== undefined && row[j] !== null && row[j] !== "") { m = j + 1; break; }
      return m;
    }
    getMaxRows() { return this.maxRows; }
    getMaxColumns() { return this.maxCols; }
    getRange(r, c, nr, nc) { return new Range(this, r, c, nr || 1, nc || 1); }
    getDataRange() { return new Range(this, 1, 1, Math.max(1, this.getLastRow()), Math.max(1, this.getLastColumn())); }
    insertRowsAfter(after, n) {
      if (after < this.rows.length) {
        this.rows.splice(after, 0, ...Array.from({ length: n }, () => []));
        this.fmt.splice(after, 0, ...Array.from({ length: n }, () => undefined));
      }
      this.maxRows += n;
    }
    deleteRows(start, n) {
      if (start < 1 || start + n - 1 > this.maxRows) throw new Error("deleteRows out of bounds");
      if (this.maxRows - n < 1) throw new Error("Cannot delete all rows");
      this.rows.splice(start - 1, n);
      this.fmt.splice(start - 1, n);
      this.maxRows -= n;
      this.trim();
    }
    deleteColumns(start, n) {
      if (start < 1 || start + n - 1 > this.maxCols) throw new Error("deleteColumns out of bounds");
      for (const row of this.rows) row.splice(start - 1, n);
      for (const row of this.fmt) if (row) row.splice(start - 1, n);
      this.maxCols -= n;
    }
    clearContents() {
      this.rows = [];
      return this;
    }
    setFrozenRows(n) { this.meta.frozen = n; }
    setColumnWidth(c, w) { (this.meta.colWidths = this.meta.colWidths || {})[c] = w; }
  }

  class Spreadsheet {
    constructor(tz, zones, withDefaultSheet) {
      this.tz = tz || "America/Los_Angeles";
      this.zones = zones;
      this.sheets = withDefaultSheet === false ? [] : [new Sheet(this, "Sheet1")];
      this.fault = null;
    }
    getSheetByName(n) { return this.sheets.find((s) => s.name === n) || null; }
    getSheets() { return this.sheets.slice(); }
    insertSheet(name, index) {
      if (this.getSheetByName(name)) throw new Error("A sheet with the name " + name + " already exists");
      const sh = new Sheet(this, name);
      if (index === undefined) this.sheets.push(sh);
      else this.sheets.splice(index, 0, sh);
      return sh;
    }
    deleteSheet(sh) { this.sheets = this.sheets.filter((s) => s !== sh); }
    getSpreadsheetTimeZone() { return this.tz; }
    setSpreadsheetTimeZone(tz) {
      this.zones.offsetMs(0, tz); // invalid -> throws
      this.tz = tz;
    }
    getUrl() { return "https://docs.google.com/spreadsheets/d/TEST/edit"; }
    getId() { return "TEST"; }
  }

  /* ---------------- saving and restoring (phone) ---------------- */
  function encodeValue(v) {
    if (v instanceof Date) return { $d: v.getTime() };
    if (typeof v === "number" && !isFinite(v)) return "";
    return v === undefined ? null : v;
  }
  function decodeValue(v) {
    if (v && typeof v === "object" && "$d" in v) return new Date(v.$d);
    return v === null ? undefined : v;
  }
  /** Number formats run-length encoded: a raw tab is mostly identical "@" rows. */
  function encodeFmt(fmt, n) {
    const runs = [];
    for (let i = 0; i < n; i++) {
      const key = fmt[i] ? JSON.stringify(fmt[i]) : "";
      const last = runs[runs.length - 1];
      if (last && last[1] === key) last[0]++;
      else runs.push([1, key]);
    }
    return runs;
  }
  function decodeFmt(runs) {
    const out = [];
    for (const [count, key] of runs || []) {
      const row = key ? JSON.parse(key) : undefined;
      for (let i = 0; i < count; i++) out.push(row ? row.slice() : undefined);
    }
    return out;
  }
  function saveSpreadsheet(ss) {
    return {
      tz: ss.tz,
      sheets: ss.sheets.map((sh) => ({
        name: sh.name, maxRows: sh.maxRows, maxCols: sh.maxCols, meta: sh.meta,
        rows: sh.rows.map((r) => r.map(encodeValue)),
        fmt: encodeFmt(sh.fmt, Math.max(sh.fmt.length, sh.rows.length)),
      })),
    };
  }
  function loadSpreadsheet(data, zones) {
    const ss = new Spreadsheet(data.tz, zones, false);
    for (const s of data.sheets || []) {
      const sh = new Sheet(ss, s.name, s.maxRows, s.maxCols);
      sh.meta = s.meta || {};
      sh.rows = (s.rows || []).map((r) => r.map(decodeValue));
      sh.fmt = decodeFmt(s.fmt);
      ss.sheets.push(sh);
    }
    return ss;
  }

  /* ---------------- the Apps Script globals Code.gs expects ---------------- */
  function makeServices(env) {
    const ui = {
      ButtonSet: { YES_NO: "YES_NO", OK: "OK" },
      Button: { YES: "YES", NO: "NO", OK: "OK" },
      alert(a, b, c) {
        env.alerts.push(b === undefined ? a : a + " | " + b);
        return c ? env.alertAnswer : "OK";
      },
      showModalDialog(html, title) { env.dialogs.push({ title, html: html.html }); },
      createMenu() {
        const m = { items: [], addItem(t, f) { this.items.push([t, f]); return this; }, addSeparator() { return this; }, addToUi() { env.menu = this.items; } };
        return m;
      },
    };
    return {
      SpreadsheetApp: {
        getActiveSpreadsheet: () => env.ss,
        getUi: () => {
          if (!env.uiAvailable) throw new Error("Cannot call SpreadsheetApp.getUi() from this context.");
          return ui;
        },
      },
      Utilities: env.utilities,
      LockService: {
        getScriptLock: () => ({ tryLock: () => env.lockFree, releaseLock: () => {} }),
      },
      PropertiesService: {
        getScriptProperties: () => ({
          getProperty: (k) => (k in env.props ? env.props[k] : null),
          setProperty(k, v) { env.props[k] = String(v); return this; },
          setProperties(o) { for (const k of Object.keys(o)) env.props[k] = String(o[k]); return this; },
          deleteProperty(k) { delete env.props[k]; return this; },
        }),
      },
      ContentService: {
        MimeType: { JSON: "JSON", TEXT: "TEXT" },
        createTextOutput: (t) => ({ content: t, setMimeType() { return this; }, getContent() { return this.content; } }),
      },
      MailApp: { sendEmail: (to, subject, body) => env.mails.push({ to, subject, body }) },
      Session: { getEffectiveUser: () => ({ getEmail: () => "owner@example.com" }) },
      ScriptApp: {
        getService: () => ({ getUrl: () => env.serviceUrl }),
        getProjectTriggers: () => [],
        deleteTrigger() {},
        newTrigger() {
          const t = { timeBased: () => t, everyDays: () => t, atHour: () => t, onWeekDay: () => t, create: () => t };
          return t;
        },
        WeekDay: { MONDAY: "MONDAY" },
      },
      HtmlService: {
        createHtmlOutput: (html) => ({ html, setWidth() { return this; }, setHeight() { return this; } }),
      },
      Logger: { log: (m) => env.logs.push(String(m)) },
    };
  }

  function newEnv(ss, utilities, opts) {
    opts = opts || {};
    return {
      ss, utilities, props: {}, mails: [], alerts: [], dialogs: [], logs: [],
      lockFree: true, uiAvailable: opts.ui !== false, alertAnswer: "YES",
      serviceUrl: opts.serviceUrl === undefined ? null : opts.serviceUrl,
    };
  }

  /** Date whose no-argument form returns a fixed instant (tests only). */
  function fixedClock(RealDate, nowMs) {
    class FixedDate extends RealDate {
      constructor(...a) {
        if (a.length === 0) super(nowMs);
        else super(...a);
      }
      static now() { return nowMs; }
    }
    return FixedDate;
  }

  return { makeUtilities, tableZones, Range, Sheet, Spreadsheet, saveSpreadsheet, loadSpreadsheet, makeServices, newEnv, fixedClock };
})();

if (typeof module !== "undefined" && module.exports) module.exports = SheetMock;
