# Jarvis Home (v1 — TV remote)

An Android app for you and your dad: tap the mic, say "open Netflix" (or
"buka Netflix," or "turn on the TV"), and it happens on your Android TV. No
smart-home hub yet — this is step one, proving the phone-to-TV link works,
using the smart TV you already have.

## What it does right now

- Talk or tap a button to open Netflix, YouTube, Disney+, or Prime Video
- Wake the TV from standby, or put it to sleep
- Understands English and a few Bahasa Indonesia phrases
  ("nyalakan," "matikan," "buka")

## One-time setup on the TV

1. On the Android TV: **Settings → Device Preferences → About**, then tap
   "Build" seven times to unlock Developer Options.
2. Go to **Settings → Device Preferences → Developer Options**, turn on
   **Network debugging**. The TV will show its IP address here — write it
   down, you'll need it in the app.
3. Make sure the TV and phone are on the same WiFi.
4. (Optional, for "turn on" from fully off) Look for a TV setting called
   something like "Quick start," "Networked standby," or "Wake on LAN" and
   turn it on. Also find the TV's **MAC address** (usually in
   Settings → Network, or Developer Options) if you want this to work.

## Building the app (free, via GitHub Actions)

You don't need Android Studio installed anywhere for this.

1. Create a new GitHub repository (it can be private or public — both get
   free Actions build minutes on a personal account).
2. Upload every file from this project into it, keeping the folder
   structure exactly as it is (the `.github/workflows/build.yml` file is
   what makes the build happen automatically).
3. Push/commit to the `main` branch. GitHub starts building automatically —
   you can watch it under the repo's **Actions** tab.
4. When it finishes (a green checkmark, a couple of minutes), open that
   run, scroll to **Artifacts**, and download `jarvis-home-apk`. Unzip it —
   inside is `app-release.apk`.

## Installing it on your phone

1. Get `app-release.apk` onto your phone (email it to yourself, upload to
   Google Drive, whatever's easiest).
2. Open it from your phone's file manager. Android will ask to allow
   installing from that source the first time — allow it, then install.
3. Open Jarvis Home, type in the TV's IP address from setup step 2, and
   tap Save.
4. The very first time it talks to the TV, **the TV screen will show a
   popup asking to allow this connection** — tick "always allow from this
   device" and accept it. After that one time, it won't ask again.
5. Tap the mic and try "open Netflix."

## If something doesn't work

- **"Can't reach the TV"** — double-check the IP address (it can change if
  your router reassigns it — a lot of routers let you set a fixed/"static"
  IP for the TV, which is worth doing so you don't have to update this
  every so often), that Network debugging is still on, and that you
  accepted the popup on the TV screen.
- **An app opens the wrong thing, or nothing** — different TV brands
  sometimes use a slightly different internal name for the same app. Tell
  me which app misbehaves and I'll help track down the right one for your
  exact TV.
- **"Turn on" doesn't work from fully off** — this is the one thing that
  depends entirely on your specific TV supporting network wake-up at all;
  not all of them do. Waking it from standby (screen asleep, but still on)
  always works through this app either way.

## What's next

This is deliberately the simplest possible first version — a phone talking
straight to one TV. The bigger "smart house" plan (a real hub, smart bulbs,
etc.) builds on top of this once this part is solid.
