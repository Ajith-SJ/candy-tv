# Candy & Internet

**A calm, ad-free home screen and a real TV browser for Google TV**, built for and tested on a
Chromecast with Google TV 4K.

![Candy home screen](docs/screenshots/home.png)

## Why it's good

- **No ads, no "sponsored" rows, no autoplaying trailers.** Your apps, what you were watching,
  and nothing else.
- **It looks after you, not the other way round.** Candy tells you *when to leave home* for the
  next train, reminds you over whatever you're watching, follows delays, notices when you missed
  one, and nudges you to bed at night.
- **Fast on cheap hardware.** Native Android views, measured frame by frame on a 2 GB Chromecast:
  no web UI, no heavy animations.
- **Private by design.** No account, no tracking, no cloud. Router stats are read without a
  password. Everything that leaves the TV is listed below.
- **Reversible.** Nothing of Google's is removed or disabled. Turn one setting off and the TV is
  exactly as before.
- **A browser that works with a remote.** Proper pointer, smooth scrolling, ad blocking, number
  pad for phone/OTP fields, and it pauses silent trailers so streaming sites stay smooth.

| Departures: when to leave home | A reminder over whatever is playing |
|---|---|
| ![Departures](docs/screenshots/departures.png) | ![Reminder](docs/screenshots/reminder.png) |
| **Home network, live** | **Candy settings** |
| ![Home network](docs/screenshots/network.png) | ![Settings](docs/screenshots/settings.png) |

## Try it

**With Claude Code** (or another AI coding assistant): open this repo and say
*"Install Candy on my TV at 192.168.x.x"*. [CLAUDE.md](CLAUDE.md) tells it exactly what to do and
when to ask you first.

**Without an AI assistant**, about 10 minutes:

1. **On the TV**: Settings → System → About → press *Android TV OS build* 7 times. Then
   Settings → System → Developer options → turn on **Wireless debugging** (or USB debugging) and
   note the TV's IP address.
2. **On your computer**: install [Android platform-tools](https://developer.android.com/tools/releases/platform-tools)
   (it contains `adb`), and download [`dist/Candy.apk`](dist/Candy.apk) and
   [`dist/Internet.apk`](dist/Internet.apk) from this repo.
3. **Connect**: with Wireless debugging, the TV shows a pairing code under *Pair device with
   pairing code*:
   ```bash
   adb pair <TV-IP>:<pairing-port> <code>
   adb connect <TV-IP>:<port shown on the Wireless debugging screen>
   ```
4. **Install**:
   ```bash
   adb install -r Internet.apk
   adb install -r Candy.apk
   ```
5. **Allow what the TV has no screen for**, then make Candy the home screen. All commands are in
   [Grant permissions](#grant-permissions) below.
6. **On the TV**: press Home. Set your address on the weather chip, and mark your phone in
   *Home network* so Candy knows when you've left for a train.

To build from source instead, see [Build](#build).

## Candy, the home screen

- **A widget row at the top**, like a phone's home screen:
  - **Continue watching**, large: from apps that share it with Android TV (Prime Video, ZDF, …)
    and from titles watched in Internet. Finished episodes say *Next episode*; partly watched ones
    *Resume* with a progress bar.
  - **Now playing** while music plays (Spotify, YouTube Music…): cover, song, ⏮ ⏯ ⏭.
  - **Today**: time on the TV, idle time, and the apps it went to (music counted by listening
    time, which Android's screen time misses).
  - **Departures**: the next train to catch, *Leave in 4 min* / *Leave now*, then two more.
- **Round buttons in the top bar**: VPN on/off switch, a timer that rings over whatever is
  playing (with a reason like 🍕 Pizza and its usual time, or any number of minutes; when it's
  done a card in the middle says *Pizza is ready!* and counts the extra time up), a sleep timer (pauses playback, then turns the TV off), TV off, and settings.
- **Soundbar volume, on screen**: if your soundbar has Chromecast built in (e.g. Samsung
  Q-series), a card shows its real level (*24 / 100*) whenever it changes, over any app.
- **Your apps** row, and **screen time** per app (today, this week, top apps).
- **Weather** for home (Open-Meteo), **VPN status** with the country websites see you in.
- **Departures** from the stops within walking distance of home, with *when to leave home* for
  each one, live delays and cancellations (*On time*, *Delayed*, *Cancelled* pills).
  - Press OK on a departure to **plan to catch it**. Candy reminds you over whatever is playing
    (5 minutes before, then *time to leave*), follows delays, and asks *"missed it?"* with the
    next option if you're still watching.
- **Home network** (FRITZ!Box only): devices connected right now with real names and models,
  live speed, data used today, and a 7-day chart.
- **Clock over films and apps** (corner, three brightness levels), **bedtime reminders** at
  21:00, 23:00 and 00:00, with an optional switch-off at midnight.
- **Screensaver and always-on display**: a big clock, date, India time, weather, birthday
  countdowns (glowing hearts, set over adb), the next departures and what's playing, on black. Starts as a screensaver, then after 10 minutes turns
  into a dim always-on display (or pick either one in Candy settings). Dimmed further at night
  and moves a little every minute, so it's safe on OLED.
- **Remote follows the TV**: moved the Chromecast to another TV? *Candy settings → Set up the
  remote for this TV* reads the TV's brand over HDMI and points the remote's volume and power
  buttons at it (input goes over HDMI-CEC), clicking through Google's remote settings for you.
  Needs Android 13+ and the TV in Google's remote list (otherwise volume and power fall back to HDMI-CEC).
- **Second clock** for family abroad (India by default; change `Asia/Kolkata` in `HomeActivity.kt`).
- **Candy settings** for all of the above.

## Internet, the browser

- Remote-controlled pointer, smooth edge scrolling, ad and tracker blocking (StevenBlack hosts).
- Picks the numeric keypad for phone-number and one-time-code fields.
- Pauses silent autoplaying trailers, so streaming home pages stay smooth.
- Watch statistics on the start page, shared with Candy, with how far into each episode you are.
- Tells you **why the picture got worse**: when a video drops to a lower resolution or stops to
  load, a small banner says whether the connection, the VPN (▲ to reconnect it) or the site is slow.
- Continue watching opens the next episode once you've finished one, and blocked pop-ups say so.

## Honest limits

- **Transit data** comes from VRR's public EFA service (Verkehrsverbund Rhein-Ruhr). It covers
  **North Rhine-Westphalia**, Germany; elsewhere Candy finds no stops and the section stays
  hidden.
- **Soundbar volume** needs a soundbar with Chromecast built in on the same network. It is read
  only; the TV's own volume indicator (drawn by the TV, not the Chromecast) can't be hidden.
- **Smart home** devices and rooms are set once over adb (see `SmartHome.kt`); they stay on the TV.
- **Home network** needs a **FRITZ!Box** at `192.168.178.1`.
  - Candy reads it with TR-064 *status* calls that need no password; it never stores a router
    login and can't change router settings.
  - Data use is counted for the whole home, not per device. "Today" is worked out from regular
    readings of the router's running totals, so it is close, not exact.
- **The Home button**: Google TV always sends Home to its own launcher. Candy's accessibility
  service reopens Candy when that happens (hold Home for Google's launcher). This depends on
  Google TV's internals and may need updating after Google TV updates.
- **VPN chip**: written for ExpressVPN (it opens the app and uses its *connect to recent
  location* shortcut) and expects the VPN to be in India (`VPN_COUNTRY` in `HomeActivity.kt`).
  Change both for your setup.
- **Permissions Android TV has no screen for** must be granted once over adb (below). Without
  them, the matching sections stay hidden.
- Release builds are signed with the debug key. Candy reads Internet's statistics through a
  signature permission, so **both apps must be signed with the same key**.

## Build

Requirements: JDK 17 and the Android SDK (platform 35).

```bash
./gradlew assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk     # Internet
adb install -r home/build/outputs/apk/release/home-release.apk   # Candy
```

## Grant permissions

Android TV has no screen for these, so they're granted once over adb:

```bash
adb shell appops set com.home.candy GET_USAGE_STATS allow            # screen time
adb shell pm grant com.home.candy android.permission.READ_TV_LISTINGS # continue watching
adb shell pm grant com.home.candy android.permission.ACCESS_FINE_LOCATION  # stops near home, weather
adb shell appops set com.home.candy SYSTEM_ALERT_WINDOW allow        # reminders over other apps
adb shell cmd notification allow_listener com.home.candy/com.home.candy.MediaListener  # Now playing card
adb shell settings put secure enabled_accessibility_services com.home.candy/com.home.candy.HomeKeyService
adb shell settings put secure accessibility_enabled 1                # Home button, corner clock
adb shell cmd package set-home-activity com.home.candy/.HomeActivity
adb shell settings put secure screensaver_components com.home.candy/.CandyDream  # screensaver
adb shell am broadcast -n com.home.candy/.DeviceNameReceiver --es birthdays \
  '[{"name":"Sam","date":"07-23","color":"blue"},{"name":"Alex","date":"03-02","color":"pink"}]'  # countdowns
adb shell am broadcast -n com.home.candy/.DeviceNameReceiver --es remote_sync auto  # or a brand: LG
```

To undo everything, turn off **Settings → Accessibility → Candy** and uninstall the apps.
Nothing of Google's is changed or disabled.

**Your own branding:** files in `app/src/release/` (git-ignored) override the neutral icons in
release builds: `res/drawable-nodpi/app_icon.png`, `app_banner.png`, and `assets/brand_logo.png`
for the start page.

## What leaves the TV

| Service | What is sent | Why |
|---|---|---|
| Open-Meteo | Home coordinates rounded to ~1 km | Weather |
| Android Geocoder (Google) | Home coordinates | Town name for the weather chip |
| VRR EFA | Coordinates rounded to ~100 m, stop IDs, an address you type | Stops, departures, home address search |
| GeoJS | Your public IP (the VPN's) | Which country websites see |
| api.macvendors.com | First half of a device's hardware address (the maker part) | Maker names in the device list |
| Google favicon service | Bookmark domains | Icons on Internet's start page |

The FRITZ!Box, soundbar, mDNS and app usage data stay on your home network and the TV.

## Testing reminders without waiting

The reminder receivers can be fired from adb (they require the `DUMP` permission, which only the
shell and system have):

```bash
adb shell am broadcast -n com.home.candy/.PlanReceiver --ei stage 2        # "time to leave"
adb shell am broadcast -n 'com.home.candy/.Bedtime$Receiver' --ei which 0  # 21:00 reminder
```

## Licence

MIT, see [LICENSE](LICENSE). Third-party data and assets: [THIRD_PARTY.md](THIRD_PARTY.md).
