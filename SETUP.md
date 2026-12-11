# InkLayer – e-ink productivity phone for the Galaxy A55

InkLayer turns the phone into a distraction-free e-ink device, in two layers:

1. **E-ink display.** About 3 times per second it captures every window and
   redraws it on top as a paper-and-ink image. It redraws only when something
   actually changed, and does a full flash when you switch apps. Touches go
   straight through to the real app underneath.
2. **Focus.** A minimal text-only home screen with a clock, screen time,
   today's tasks and up to 7 pinned apps. It also blocks distracting apps,
   Shorts and Reels, and unwanted notifications, and turns pages with the
   volume keys like an e-reader.

No root needed. The A55 has no OEM-unlock option, so this works through the
Accessibility API (Android 14+) plus a few permissions granted from a PC.

## 1. Build the APK (on this PC)

```powershell
$env:JAVA_HOME = "D:\Android\jdk17"; $env:ANDROID_HOME = "D:\Android\sdk"
D:\Android\gradle-8.10.2\bin\gradle.bat -p "D:\e-ink App" assembleRelease
```

Output: `app\build\outputs\apk\release\app-release.apk`

## 2. Prepare the phone (once)

1. **Settings > About phone > Software information**: tap *Build number* 7 times.
2. **Settings > Developer options**: turn on **USB debugging**.
3. Plug the phone into the PC and tap **Allow** on the "Allow USB debugging?" prompt.

## 3. Install

```powershell
powershell -ExecutionPolicy Bypass -File "D:\e-ink App\install.ps1"
```

The script installs the app and grants everything it needs:

| Grant | Used for |
|---|---|
| `WRITE_SECURE_SETTINGS` | grayscale, no animations, 60 Hz, turning its own service back on |
| `MANAGE_EXTERNAL_STORAGE` appop | reading the wallpaper |
| `GET_USAGE_STATS` appop | screen time on the home screen |
| notification listener | notification filter |
| `set-home-activity` | InkLayer becomes the home screen |
| battery whitelist | stops Samsung from killing it |

If the status at the top of the app says the service is off:
**Settings > Accessibility > Installed apps > InkLayer e-ink display > On**.

## 4. Use it

**Home screen** (press Home):

- **Pinned apps**: tap to open.
- **Apps**: searchable list of every app that isn't blocked. Long-press an app to pin or unpin it (7 max).
- **Tasks**: type and press Enter to add. Tap a task to tick it off, long-press to delete. Up to 4 open tasks show on the home screen.
- **Notes**: one notepad that saves as you type.
- **Focus**: all InkLayer settings.

**Focus settings:**

- **Blocked apps**: opening one sends you home. Their notifications still arrive
  unless you switch on *Clear notifications from blocked apps*.
  Games, social media, streaming and short-video apps are pre-selected the first time.
  Phone, Settings and InkLayer can never be blocked.
- **Block Shorts, Reels**: backs out of YouTube Shorts (verified), ReVanced
  YouTube, Instagram Reels and Facebook Reels.
- **Volume keys turn pages**: volume down goes one page forward, volume up one page back.
  While music or a call is playing they change the volume as normal.
- **Only notify from calls, SMS and home-screen apps**: strict notification mode.
- **Notifications**: by default every notification arrives as normal, right away.
  All filtering is optional.
- **Deliver other notifications** (default: instantly; optional: every hour,
  every 2 hours, or 3 times a day at 12:00, 17:00 and 21:00): when batching is on,
  non-essential notifications are snoozed and Android delivers them together at
  the next delivery time. The home screen shows how many are waiting. These
  always come through right away: calls, SMS, alarms, calendar, home-screen
  apps, ongoing notifications (music, navigation) and one-time codes. Codes are
  recognised by their wording, or by Android's own "sensitive content" flag.

**How it feels like e-ink (Refresh behaviour):**

- **Page-turn scrolling** (on by default): while content is moving (scroll,
  fling, page loading), the old page stays still. Once the content settles,
  the new page appears in one jump, with no stuttering in-between frames.
  Video still updates about once a second.
- **Instant tap highlight** (on by default): whatever you tap is inverted at
  once, like a Kobo button, while the app catches up. No screenshot is needed,
  so it is immediate.
- **Apps search**: the keyboard opens straight away and Enter opens the top result.
- **Paper mode** (on by default): dark-theme screens and the keyboard are shown
  inverted, as dark ink on light paper. Photos and video are left as they are.
- **Website blocking** (on by default): opening the website of a blocked app
  (reddit.com, x.com, netflix.com...) in Chrome, Brave, Samsung Internet,
  Firefox, Edge, Opera or DuckDuckGo is backed out of.

**E-ink display settings:** text darkness, contrast, sharpening, colour
separation, grey levels, dithering, flash on app switch or every N page
turns, fade, ghosting, and pass-through apps (shown without the layer).
The **E-ink** Quick Settings tile pauses or resumes the layer.

## Known limits

- Typing shows about 1/3 second late (Android allows only about 3 screenshots per second).
- DRM video (Netflix, Prime) shows black with sound.
- Screenshots of the phone show the e-ink version.
- The permanent lock (making Focus irreversible) is not built yet.

## Pause / resume (back to a normal phone)

- **Pause InkLayer** (top of InkLayer's settings, or the **E-ink** Quick
  Settings tile): turns off the layer, grayscale, 60 Hz, no-animation mode,
  blocking, page turns and the notification filter. Your own settings are put
  back. The home-app picker then opens so you can choose One UI Home.
- **Resume InkLayer** turns it all back on and opens the picker to choose InkLayer.
- No computer or Developer options needed for either.

## Payments and Developer options

- Payment, UPI and bank apps (Samsung Wallet, Google Pay, BHIM, PhonePe,
  Paytm, HDFC, SBI, Kotak...) are always shown as they are and can never be
  blocked. So is any other app that hides its screen, except streaming apps.
- UPI apps refuse to work while **Developer options** or **USB debugging** is
  on. InkLayer only needs them while installing; its permissions stay after
  they're switched off. Keep both off day to day, and turn them on only to
  install a new version.

## Resuming after an `adb` pause (state on 2026-12-09)

The app was paused with `pm disable-user`, and USB debugging was then turned
off. To bring it back:

1. Turn on Developer options → USB debugging, and connect to the PC.
2. Run:

```powershell
D:\Android\sdk\platform-tools\adb.exe shell pm enable com.inklayer.app
```

3. Run `install.ps1`.

(Without a PC: Settings → Apps → InkLayer → Enable. The permissions are
still granted, so it works again straight away.)

## Uninstalling cleanly

Turn the layer off in the app first, so grayscale is switched off. If the screen
stays gray after uninstalling:

```powershell
D:\Android\sdk\platform-tools\adb.exe shell settings put secure accessibility_display_daltonizer_enabled 0
```

Then pick Samsung's launcher again under **Settings > Apps > Choose default apps > Home app**.

## Troubleshooting

- **Logs**: `D:\Android\sdk\platform-tools\adb.exe logcat -s InkLayer`
  (shows blocked apps, Shorts blocks, page turns and redraw stats).
- **Parts of the screen in the wrong place**: turn on *Debug outlines* and take a screenshot.
