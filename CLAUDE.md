# Installing Candy & Internet on someone's TV (for AI assistants)

You are helping a person install these two apps on their Google TV / Android TV over the network.
Work step by step, explain each step in plain words, and **ask before anything that changes their
TV's settings**. Never ask for or store passwords; nothing here needs one.

## 1. Before you start

Ask the person for:
- The TV's IP address (TV: Settings → Network & Internet → their Wi-Fi).
- That **Developer options** and **Wireless debugging** (or USB debugging) are on
  (TV: Settings → System → About → press *Android TV OS build* 7 times; then
  Settings → System → Developer options).
- Their city or full home address, if they want departures and weather (optional).

Tools needed on the computer: `adb` (Android platform-tools), JDK 17, Android SDK platform 35.
Install whatever is missing, telling the person what you install.

## 2. Connect

- Wireless debugging (Android 11+): the TV shows a pairing code and port under
  *Wireless debugging → Pair device with pairing code*.
  `adb pair <ip>:<pair-port> <code>`, then `adb connect <ip>:<port shown on the main screen>`.
- Older TVs: `adb connect <ip>:5555`.
- Check: `adb devices` lists the TV as `device`.

## 3. Build and install

```bash
./gradlew assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk     # Internet (browser)
adb install -r home/build/outputs/apk/release/home-release.apk   # Candy (home screen)
```

Both must be signed with the same key (they are, by default), or Candy can't read Internet's stats.

## 4. Grant what Android TV can't ask for on screen

Explain each one before running it. Skipping one only hides the matching section.

```bash
adb shell appops set com.home.candy GET_USAGE_STATS allow                    # screen time
adb shell pm grant com.home.candy android.permission.READ_TV_LISTINGS         # continue watching
adb shell pm grant com.home.candy android.permission.ACCESS_FINE_LOCATION     # stops near home, weather
adb shell appops set com.home.candy SYSTEM_ALERT_WINDOW allow                # reminders over other apps
adb shell cmd notification allow_listener com.home.candy/com.home.candy.MediaListener  # Now playing card (sees only what's playing)
```

**Home button and corner clock** (an accessibility service; ask first, and say it reads only the
Home key and which app is on screen):

```bash
adb shell settings put secure enabled_accessibility_services com.home.candy/com.home.candy.HomeKeyService
adb shell settings put secure accessibility_enabled 1
adb shell cmd package set-home-activity com.home.candy/.HomeActivity
```

If the person already has other accessibility services on, read the current value first
(`settings get secure enabled_accessibility_services`) and append with `:` instead of replacing it.

## 5. Adapt to the person

- **Home location**: on Candy, press OK on the weather chip → *Type my address*.
- **Transit** only works in North Rhine-Westphalia (VRR data). Elsewhere the section stays hidden;
  tell them.
- **Home network** needs a FRITZ!Box at 192.168.178.1. Otherwise it stays hidden.
- **VPN chip**: written for ExpressVPN and India (`VPN_PACKAGE`, `VPN_COUNTRY` in
  `home/src/main/java/com/home/candy/HomeActivity.kt`). Change or explain.
- **India time** next to the clock: `Asia/Kolkata` in `HomeActivity.kt` (the `tick` runnable).
  Change it to the person's second time zone, or remove it.
- **Their phone** for "did you leave for the train": Candy → Home network → OK on their phone →
  *This is my phone*.

## 6. Check it works

Open Candy (`adb shell am start -n com.home.candy/.HomeActivity`), take a screenshot
(`adb exec-out screencap -p > shot.png`) and look at it. Fire a test reminder:

```bash
adb shell am broadcast -n com.home.candy/.PlanReceiver --ei stage 2
```

Notes for the assistant:
- `am force-stop com.home.candy` and reinstalls can unbind the accessibility service: set
  `enabled_accessibility_services` again afterwards.
- adb `input keyevent KEYCODE_HOME` skips accessibility key filters; only a real remote tests the
  Home-key path.
- Don't navigate blind with D-pad key events: open screens with `am start` and check focus with
  `uiautomator dump`.

## 7. Undo

Turn off Settings → Accessibility → Candy, then `adb uninstall com.home.candy` and
`adb uninstall com.home.tvbrowser`. Nothing of Google's was changed or disabled.
