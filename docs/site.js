// The only place that knows where things live. Change these two lines if the repo moves.
var REPO = "yaqzans/health-export-sync";
var TEMPLATE_SHEET_URL = ""; // "https://docs.google.com/spreadsheets/d/<id>/copy" once the template exists

(function () {
  var links = {
    repo: "https://github.com/" + REPO,
    apk: "https://github.com/" + REPO + "/releases/latest/download/HealthExportSync.apk",
    releases: "https://github.com/" + REPO + "/releases/latest",
    script: "https://raw.githubusercontent.com/" + REPO + "/main/google-apps-script/Code.gs",
    issues: "https://github.com/" + REPO + "/issues",
    template: TEMPLATE_SHEET_URL
  };
  document.querySelectorAll("[data-link]").forEach(function (a) {
    var href = links[a.getAttribute("data-link")];
    if (href) a.setAttribute("href", href);
  });
  // Parts that only make sense once a template sheet exists
  document.querySelectorAll("[data-if-template]").forEach(function (el) {
    el.hidden = !TEMPLATE_SHEET_URL;
  });
  document.querySelectorAll("[data-if-no-template]").forEach(function (el) {
    el.hidden = !!TEMPLATE_SHEET_URL;
  });
})();
