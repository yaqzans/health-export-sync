// Node wrapper around the shared Apps Script stand-in (engine/sheet-mock.js) for testing Code.gs.
// Time zones come from Intl here; the phone app feeds the same code a table built from java.time.
"use strict";
const fs = require("fs");
const path = require("path");
const vm = require("vm");
const crypto = require("crypto");
const SheetMock = require("../../engine/sheet-mock.js");

const fmtCache = {};
function zoneParts(ms, tz) {
  let f = fmtCache[tz];
  if (!f) {
    f = fmtCache[tz] = new Intl.DateTimeFormat("en-US", {
      timeZone: tz, hourCycle: "h23", year: "numeric", month: "2-digit", day: "2-digit",
      hour: "2-digit", minute: "2-digit", second: "2-digit",
    }); // throws RangeError for an unknown zone, like Apps Script should
  }
  const p = {};
  for (const x of f.formatToParts(new Date(ms))) p[x.type] = x.value;
  return { y: +p.year, M: +p.month, d: +p.day, H: +p.hour, m: +p.minute, s: +p.second };
}
function zoneOffsetMs(ms, tz) {
  const p = zoneParts(ms, tz);
  return Date.UTC(p.y, p.M - 1, p.d, p.H, p.m, p.s) - Math.floor(ms / 1000) * 1000;
}
const intlZones = { offsetMs: zoneOffsetMs };
const Utilities = SheetMock.makeUtilities(intlZones, () => crypto.randomUUID());

const CODE_PATH = path.join(__dirname, "..", "..", "Code.gs");

function makeEnv(opts) {
  opts = opts || {};
  const ss = new SheetMock.Spreadsheet(opts.tz, opts.zones || intlZones);
  const utilities = opts.zones ? SheetMock.makeUtilities(opts.zones, () => crypto.randomUUID()) : Utilities;
  const env = SheetMock.newEnv(ss, utilities, opts);
  const context = Object.assign({ console }, SheetMock.makeServices(env));
  vm.createContext(context);
  if (opts.nowMs) context.Date = SheetMock.fixedClock(vm.runInContext("Date", context), opts.nowMs);
  const code = fs.readFileSync(opts.codePath || CODE_PATH, "utf8");
  vm.runInContext(code, context, { filename: "Code.gs" });
  env.g = context;
  env.eval = (expr) => vm.runInContext(expr, context);
  env.post = (payload) => JSON.parse(context.doPost({ postData: { contents: JSON.stringify(payload) } }).getContent());
  return env;
}

module.exports = { makeEnv, Utilities, zoneOffsetMs, zoneParts };
