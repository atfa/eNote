# Driving and verifying the app from a shell

Tapping a screen you cannot see, and reading a log that the system keeps deleting, is the hard
part of on-device development. What works, in order of reliability:

1. the app writes its own state to `files/testlog.txt` (root reads it back),
2. the app exposes hooks that a shell can trigger,
3. `dumpsys` for "is it in the foreground",
4. `logcat` - a hint only,
5. `input tap` - last resort, needs calibration.

## App side: one log line, one hook

`templates/src/**/MainActivity.java` shows the pattern. Every notable event goes to logcat
*and* to the file:

```java
void note(String msg) {
    Log.i(TAG, msg);
    try (FileOutputStream f = new FileOutputStream(new File(getFilesDir(), "testlog.txt"), true)) {
        f.write((msg + "\n").getBytes("UTF-8"));
    } catch (Exception e) { /* ignore */ }
}
```

Log both **successes and refusals** (`prop: 3 busy phase=2`), so a test can retry instead of
reporting a dead button, and log **state**, not pixels (`state: screen=menu phase=2 fps=60`).

Two hooks, because one is not enough:

* intent extra - `am start -n pkg/.MainActivity --es hook ping` -> `hook: ping`.
  Only works for a cold start: Android 14+ drops the extras when the start just brings an
  existing task to the front (`Activity not started, its current task has been brought to the
  front`).
* hook file - write `files/testhook` with one `key=value` line, the app polls it and deletes
  it (one-shot). Works for a warm app, and is the fallback when activity starts are blocked.

The hook is only handled if the render loop runs, which needs a visible activity: wake the
screen first (`input keyevent KEYCODE_WAKEUP`, `svc power stayon true`) and keep it awake for
the duration of the test.

## Reading app data back

```sh
su --mount-master -c "cat /data/data/com.example.myapp/files/testlog.txt"
```

* Plain `su -c` can show a **shadow** `/data/data` (KernelSU): writes there never reach the
  app and reads show stale or empty content. Use the global namespace for app data, reads and
  writes - `asroot_global` in `lib/root.sh`.
* If root creates a file inside the app's `files/`, `chmod 644` it or the app cannot read it.
* Do not create the `files/` directory itself as root (see `install.md`).
* No root: none of this is readable. Keep the app's diagnostics on screen (or in a
  notification) and accept manual verification.

## Shizuku shell only (ROOT=rish): `test.sh` cannot run, drive the app with `run-as`

`have_root` treats Shizuku's `rish` as root, so `test.sh` gets past its root gate and then dies
at `waitfor 'http server on'`: `readlog`/`readtlog` go through `asroot_global` -> `rish -c cat
/data/data/<pkg>/files/...`, and the shell uid (2000) cannot read app-private files. The run
looks like "the go http server never came up" and says nothing about the code under test.
Re-running it only burns minutes. Check first:

```sh
. "$LIB/common.sh"; detect_root; echo "$ROOT"      # rish => do not run test.sh
```

Verify on such a device with the app's own debuggable flag instead (`android:debuggable="true"`
in the manifest, which these builds set):

```sh
# 1) write the jseval gate the app checks for (created as the app user, not root)
rish -c 'run-as <pkg> touch files/enote/.devmode'

# 2) hand a payload to the running app; the hook queues it into the WebView
ARG=$(cat "$TMPDIR/payload.json")          # {"js":"..."}
rish -c "am start -n <pkg>/.MainActivity --es hook jseval --es arg '$ARG'"

# 3) read the console output back
rish -c 'run-as <pkg> tail -40 files/testlog.txt'
```

* Payloads are `console.log("TAG ...")` lines; `run-as` prints them as `web console: TAG ...`.
* Give each payload a **unique TAG** and `grep` for it: `testlog.txt` is append-only across runs,
  so a stale line from the previous run passes the check without the action happening.
* The app must be in the foreground and awake (`input keyevent KEYCODE_WAKEUP`); a payload sent
  to a backgrounded WebView sits in the queue until the page is visible again. If the logs stay
  empty, start the activity without `--es hook` first, wait for `web: page finished`, then send
  the payload.
* The payload runs **outside** module scope: only names on `window` (`__enoteActions`,
  `__enote.state`, `__enote.vue`) are reachable. A bare module-level function name fails with
  `ReferenceError: ... is not defined` - that is a harness error, not an app bug.
* Never use backticks in a payload: these projects shell-quote payloads through `sh`, and the
  string scanners in `tools/*.js` reject them.
* To stage fixture files the app can read, copy through `run-as` (app uid), not as root:
  `rish -c "run-as <pkg> sh -c 'echo <base64> | base64 -d > files/enote/inbox/x.png'"`.
  Files under Termux's own `$HOME`/`$PREFIX` are **not** readable by the app uid, so
  `pm`/`run-as` copies from there fail silently.
* Anything destructive (deleting real user data) is out of scope: stage a throwaway fixture,
  assert on that, delete the fixture.

Keep the full `test.sh` suite for a machine with real `su` - it covers install, reset, and the
cross-run state that the `run-as` path deliberately does not touch.

## Liveness

* `pidof` proves nothing: a finished activity leaves the process alive.
* `dumpsys window | grep mCurrentFocus` is the usual check, but under memory pressure
  `dumpsys` can return empty while the app is in front. Fall back to
  `dumpsys activity activities | grep mResumedActivity` (`probe.sh` does both).
* The best liveness signal is the app itself: "it answered a hook less than N seconds ago".
* The lowmemorykiller does kill games mid-run. Make the harness *restart and retry*
  (`ensure` helper) instead of failing the run, and keep the test sections re-runnable
  (`./test.sh props`) so a flaky check can be repeated in a loop.

## Harness patterns that survive this environment

```sh
readlog() { asroot_global "cat '$TLOG' 2>/dev/null" 2>/dev/null || true; }
waitfor() { n=0; while [ "$n" -lt "$2" ]; do readlog | grep -Eq "$1" && return 0; sleep 1; n=$((n+1)); done; return 1; }
```

* **Poll for the line, never sleep once.**
* **Clear the log after the action**, not before: every hook appends a state line, and a stale
  line would let the check pass without the action happening.
* `set -eu` plus `X=$(readlog | grep foo)` is a landmine: grep returning 1 kills the script.
  Append `|| true`.
* Logcat is not an assertion channel on many phones (MIUI, sensors, audio HAL flooding evicts
  your lines within seconds). `su -c "logcat -G 16M"` helps a little; the file is the channel.
* `dumpsys`, `screencap` and app data need root; `test.sh` exits 3 ("skipped") without it.

## Taps, when there is no other way

Canvas UIs have no view hierarchy to query, so a tap test must be driven by geometry the app
itself logs:

* log `layout: view=x,y WxH win=x,y` from `getLocationOnScreen()` and add that offset to every
  tap - the status bar / gesture area is not a constant offset (immersive mode, peeking bars,
  freeform windows all change it);
* log the hit the app received (`touch: down x,y spot=100`) and confirm each tap by that line,
  repeating the tap if the app never saw it (peeking system bars can swallow one);
* a drawn button that was never added to the hotspot list swallows taps silently - drive at
  least one real `input tap` per button and assert the activation line;
* handle BACK in the Activity (`onKeyDown`/`onBackPressed`), not in a SurfaceView: it is not
  focusable by default, so the key never arrives and the activity silently finishes.

## What "PASS" must mean

`test.sh` in a project should prove behaviour, not that a process exists: install clean, start
with a hook, assert the hook line, assert a state line, assert the app is still in the
foreground, and delete nothing that a later run needs. The worked example is a Canvas game
whose test installs, plays via hooks, taps real buttons, presses BACK, and reads the save file
back after a restart - that is the level a regression test has to reach to be worth running.
