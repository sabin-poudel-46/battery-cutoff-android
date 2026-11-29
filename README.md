# Battery Cutoff

Powers your Android phone off automatically when the battery drops to a level you choose (1–100%).

**Download:** `BatteryCutoff.apk` from the [Releases](../../releases/latest) page (signed, Android 9+).

## Install
1. Copy `BatteryCutoff.apk` to the phone and open it, or run `adb install BatteryCutoff.apk`.
2. Allow "Install unknown apps" for the file manager or browser when Android asks.

## Setup (in the app, under the Setup card)
| Step | Needed? | Why |
|---|---|---|
| Notifications | Yes | The monitor runs as a foreground service with a status notification. Also used for the countdown and alerts. |
| Battery optimisation → Unrestricted | Yes | Stops Android from killing or delaying the monitor. |
| Accessibility service | Yes, for no-root power off | Opens the power menu and taps "Power off" for you. |
| Shizuku | Optional | A real shutdown command without root. Tried first if it's granted. |
| Root | Optional | `svc power shutdown`. Tried first if root is confirmed. |

**Android 13+ sideloaded apps:** Accessibility is greyed out ("Restricted setting") until you allow it:
1. Go to App info → ⋮ (top right) → **Allow restricted settings**.
2. Turn the service on again.

**Samsung / Xiaomi / Oppo / Vivo / Huawei / OnePlus:** also turn on Auto-start and set battery to "Unrestricted" or "No restrictions". Lock the app in recents if your phone has that option. See https://dontkillmyapp.com for model-specific steps.

## How it behaves
- **Fires once** when the level reaches the threshold. Example with 20%: nothing happens at 21%, it fires at 20%.
- **Countdown:** fires after a grace countdown (default 15 s). The countdown notification has **Cancel** and **Do it now**.
- **Charging:**
  - Plugging in during the countdown cancels it.
  - It never fires while charging.
  - It re-arms after the battery charges back above the threshold.
- **Big drops:** a sudden fall (30% → 18%) still fires.
- **Below the threshold at start:** after rebooting or changing the threshold while already below it, it won't fire until the phone has charged above the threshold again. This avoids a shutdown loop.
- **Action "Automatic" tries these in order:** Shizuku → root → Accessibility power off → lock screen → alert notification.

## What survives what
| Situation | Result |
|---|---|
| App closed or swiped from recents | Keeps working. The monitor is a separate foreground service. |
| Process killed by the system or low memory | Restarted automatically (about 2 s in testing). A 15-minute watchdog alarm is a second safety net. |
| Reboot | Starts again at boot, even before you unlock. |
| App update | Restarts automatically. |
| **Settings → Force stop** | **Stops until you open the app again.** Android blocks every app from running after a Force stop, and no app can get around this. |

## Testing safely
- In the app, the **Test** button runs the selected action after the countdown. The phone **will** power off.
- To test the battery trigger, connect the phone over USB and run:
  ```
  adb shell dumpsys battery unplug
  adb shell dumpsys battery set level 15
  adb shell dumpsys battery reset   # restore
  ```

## Building
```
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew testReleaseUnitTest assembleRelease
```
Keep `release.jks` and `keystore.properties` safe. Updates must be signed with the same key, or Android refuses to install them over the current version.
