# InkLayer

Turns an ordinary Android phone (built on a Samsung Galaxy A55) into a
distraction-free e-ink phone, with **no root**.

- **E-ink display layer.** An accessibility service captures each window about
  3 times a second and redraws it on an overlay as paper and ink. It only
  redraws when something actually changed, and flashes on app switch. It also
  does page-turn scrolling, instant tap highlights, and a paper mode that shows
  dark screens as dark ink on light paper.
- **Focus layer.** A minimal text-only home screen with a clock, screen time,
  tasks and notes. It blocks apps and their websites, YouTube Shorts and
  Reels, turns pages with the volume keys, and can batch notifications. Calls,
  SMS, one-time codes and payment apps are never held back.

Kotlin, Android 14+ (`minSdk 34`), no dependencies beyond the Android SDK.
Built with [Claude Code](https://claude.com/claude-code).

See [SETUP.md](SETUP.md) for building, installing over adb, and all the
features and settings.
