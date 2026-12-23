<p align="center"><img src="docs/icon.svg" width="104" alt="Health Export Sync icon: a heart with a pulse line"></p>

<h1 align="center">Health Export Sync</h1>

<p align="center">Your Android health data in your own Google Sheet, kept up to date by itself,<br>
so ChatGPT, Gemini, Claude or any other AI can read it.</p>

<p align="center"><a href="https://github.com/yaqzans/health-export-sync/releases/latest/download/HealthExportSync.apk"><b>Download the app (APK, 17 MB)</b></a><br>
Android 9 or newer. The download starts straight away.<br>
<a href="https://yaqzans.github.io/health-export-sync/">See the website</a></p>

<p align="center">
<img src="docs/shots/today-dark.png" width="200" alt="Today: steps, sleep and heart rate">
<img src="docs/shots/week.png" width="200" alt="What is unusual this week, exercise and workouts">
<img src="docs/shots/trends.png" width="200" alt="Trends: a tile for every number">
<img src="docs/shots/steps-dark.png" width="200" alt="Tap a tile for its history">
</p>

<p align="center"><sub>The numbers in the pictures are made up.</sub></p>

## Why

I wanted to ask an AI about my own health data. On Android that data sits inside Health Connect, and there was no
simple way to hand it over. Some assistants have started adding their own connection, but it depends on which one you
use, which country you live in and which plan you pay for. In December 2026, ChatGPT's and Claude's were US only,
Claude's needed a paid plan, and I found none in the Gemini app.

Every one of them can read a table, though. So this app puts your data in a spreadsheet you own, and you share it with
whichever AI you like.

**There is no AI in the app and no subscription.** Its job is to keep your health data synced to your sheet, automatically
and for free. You can also see your main numbers and charts in the app itself. Using an AI is optional, and you use your
own.

## Install

1. Tap [Download the app](https://github.com/yaqzans/health-export-sync/releases/latest/download/HealthExportSync.apk) on your phone and open the file. If Android asks, allow your browser to install apps.
2. Tap **Allow health data** and switch everything on.
3. Tap **Sign in with Google**. On Google's screen, tick the box about Google Drive files, then Continue.

That is all. The app makes the sheet, formats it and keeps it synced. [Step by step, with pictures](https://yaqzans.github.io/health-export-sync/setup.html).

## Use it with an AI

Tap **Copy for AI** in the app, paste it into any chat and ask what you like. On a computer, the same text is in the one cell of the
sheet's **LLM_Packet** tab. Or connect your assistant
to Google Drive and give it the link to the sheet. [More on this](https://yaqzans.github.io/health-export-sync/ai.html).

## What it does

- **Syncs by itself** every 1, 6, 12 or 24 hours, with the app closed. "Sync now" is there too.
- **Works with any brand** that writes to Health Connect: Fitbit, Samsung Health, Mi Fitness, Huawei Health, Garmin,
  Oura and more. It only shows what your devices record.
- **Shows your numbers** in the app: today, trends with 7, 30 and 90 day charts, and what is unusual for you.
- **Tells you when there is an update.**
- **Tells you if it stops**, with the reason in plain words and one button to fix it.
- **Keeps one sheet.** Reinstall or change phones, sign in with the same account, and it carries on where it left off.
- **Lets you pick who to trust.** When your watch and your phone disagree, you choose which app counts.
- **Leaves your edits alone.** Add tabs, notes or columns. If something of the app's gets deleted, it puts it back.

## Privacy

There is no server, no ads and no analytics. Your data goes from your phone to your own Google Drive, and the app can
only open the one spreadsheet it made. What you then share with an AI is up to you.
[Full privacy page](https://yaqzans.github.io/health-export-sync/privacy.html).

This is not a medical device. Watch data is a useful signal, not a diagnosis.

## Build it yourself

JDK 17, Android SDK 35 and Gradle 8.9: `gradle assembleDebug`. Google sign-in only works in builds signed with a key
registered in a Google Cloud project, so your own build needs your own project.

Tests: `node tests/gas/run.js`, `node tests/gas/phone-test.js` and `gradle testDebugUnitTest`.

The summaries come from `google-apps-script/Code.gs`, which runs inside the app in a small JavaScript engine (QuickJS).
Only the cells that changed are written to the sheet.

## Licence

[MIT](LICENSE). Made by [yaqzans](https://github.com/yaqzans).
