# Installing and launching on the device

`install.sh` is short; this file explains why each line is there.

## The apk must be readable by system_server

`pm install` hands the file to `system_server`, which runs with its own SELinux domain and
**cannot read `/data/data/com.termux/...`**. Copy the apk somewhere world-readable first:

```sh
su -c "cp $PWD/app.apk /data/local/tmp/com.example.myapp.apk && chmod 644 /data/local/tmp/com.example.myapp.apk"
su -c "pm install -r -g /data/local/tmp/com.example.myapp.apk"
```

`-g` grants all runtime permissions at install time, so a test never has to tap a dialog.
`-r` reinstalls over an existing copy.

## A verifier dialog can block `pm install` forever, even as root

On several OEM ROMs the package verifier intercepts installs - including root `pm install` -
and waits for a human: `pm install` prints nothing, never returns, and logcat shows
`Play Protect doesn't know this app` / `file:///data/app/vmdl...tmp`. The old escape hatch
`pm install --disable-verification` was removed in Android 16 (`Unknown option`).

With real root `install.sh` does **one bounded attempt** (`timeout -k 5 120 pm install …`) and
then opens the system installer; it does not retry, because on the phones where this bites the
result alternates between Success, `INSTALL_FAILED_ABORTED: User rejected permissions` and a
multi-minute hang, so a retry is a coin flip that costs minutes.

`silent-install.sh` (run by `setup-toolchain.sh`, or by hand with real root) turns the
verification path off with `settings put`:

```
global package_verifier_enable 0      global package_verifier_user_consent -1
global upload_apk_enabled 0           global verification_required 0
global verifier_verify_adb_installs 0 secure install_non_market_apps 1
```

Some ROMs do not know every key; each failure is reported and skipped. Re-run after a factory
reset. If installs still hang, install once by hand and watch which dialog appears.

With Shizuku's shell this script is a **no-op that looks successful**: `settings put` needs
`WRITE_SECURE_SETTINGS`, `rish -c` exits 0 anyway, and reading the keys back shows `null`.
Do not trust it on a no-root phone - that is why `install.sh` no longer calls it.

## Without root

`pm install` from an app uid fails on Android 11+ (`SecurityException: uid ... does not have
permission android.permission.INSTALL_PACKAGES`), and `am`/`dumpsys`/`screencap` are shell-only.
The supported path is one tap:

```sh
termux-open app.apk        # opens the system installer; tap Install
```

`install.sh` does this automatically when it finds no root and exits 0. Everything after the
tap - launching with extras, reading logs, screenshots - needs root, so `test.sh` reports
"skipped" (exit 3) instead of pretending.

## Shizuku's `rish` is not root

`rish` runs commands as shell (uid 2000). That is enough for `pm install` from
`/data/local/tmp`, `am`, `input`, `dumpsys` and `screencap`, but not for app-private files or
the virtual display. Two traps, both observed on a no-root vivo phone:

1. **`rish -c` exits 0 whatever happens** - Shizuku down, command missing, permission denied.
   Never trust the exit code; check output (`id -u`, a write to `/data/local/tmp`) or a size.
2. **The shell cannot read `/data/data/com.termux`**, so `asroot "cp $APK ..."` stages nothing.
   `install.sh` copies the apk to `/storage/emulated/0/Download` first, then has `rish` copy it
   to `/data/local/tmp` and compares byte counts.

A Shizuku shell is **not** a silent installer on such a ROM: `pm install` from uid 2000
alternates between Success, `INSTALL_FAILED_ABORTED: User rejected permissions` and a
multi-minute hang, with or without `-g`, and wrapping it in `timeout` deterministically flips
it to the failure. So `install.sh` does not try: with `rish` (no `real_root`) it goes straight
to `termux-open` - one tap. `--bg` requires `real_root` (`su`/`sudo`); with `rish` it warns and
installs normally.

What `Success` means there: the shell's `pm install` **raises the system installer dialog and
blocks on it**. It prints `Success` only after somebody taps Install; with nobody at the screen
the dialog eventually goes away and the same command ends as `INSTALL_FAILED_ABORTED: User
rejected permissions`. A stream of `Success` lines therefore proves a human was tapping, not
that unattended installs work - do not read `lastUpdateTime` changing as evidence to the
contrary. Two consequences for an agent:

* never report a `rish` install as "silent" or unattended; the tap is the approval step,
* a blocked/timed-out `pm install` leaves a live install session behind - `pm install-abandon
  <id>` (or let it expire) before retrying, otherwise the next attempt reuses the dialog.

So the install sequence on a Shizuku-only device is three steps, in this order:

1. **Notify first** (`termuxtation notify --title ... --key install.<pkg>.<version>`) and say in
   chat what will be installed (package, version, digest) and what it is for.
2. **Wait for the human to say go** - an explicit "now you can start it". Starting the installer
   before that leaves a dialog nobody is watching: the shell blocks, the session times out, and
   the run dies as `User rejected permissions` after several minutes of nothing.
3. Only then run `pm install -r -g` with a bounded `timeout` (2-3 min covers a human tap), and
   confirm afterwards by reading `versionName`/`versionCode` plus the signer from the installed
   package - not from the exit code alone.

## Unattended install: let the screen-control agent press the button

The tap that `pm install` waits for can be supplied by the on-device UI automation
(`termuxtation ui ...`, see the `termuxtation-screen-control` skill) instead of the human.
Verified end to end on the vivo ROM: `pm install` from `rish` → PackageInstaller dialog
("继续安装") → agent taps it → the same shell command returns `Success`.

```sh
# 1) stage (system_server must be able to read the apk)
rish -c "cp /storage/emulated/0/Download/app.apk /data/local/tmp/app.apk"

# 2) start the install in the background: it blocks on the dialog
( rish -c 'pm install -r -g /data/local/tmp/app.apk' > "$TMPDIR/pm.out" 2>&1 & )

# 3) poll until the installer owns the screen, then tap its confirm button by node id
termuxtation ui dump --max 120 | grep -q com.android.packageinstaller && \
  termuxtation ui tap --node <id of the 继续安装 / 安装 button>

# 4) the background command prints Success; verify from the package, not the exit code
cat "$TMPDIR/pm.out"
rish -c "dumpsys package <pkg> | grep -E 'versionCode=|lastUpdateTime='"
```

* The confirm button on this ROM is **继续安装** (unknown-sources flow), not 安装; match
  `继续安装` / `安装` / `更新` / `继续` and pick the one with `click: true`.
* Never tap 取消 and never dismiss the dialog: an aborted install returns
  `INSTALL_FAILED_ABORTED`.
* `ui dump` must be re-run before each tap (node ids are only valid for the dump that
  produced them).
* No `am force-stop` anywhere in this path - that is what kept `default_input_method` intact
  across this install, unlike the force-stop routine documented above.
* Unattended tapping does not remove the approval requirement: record the install in the
  agent-attention ledger and wait for the user's go-ahead before starting step 2. Tapping the
  dialog is execution, not permission.

## Do not `am force-stop` an app that is the current default IME

Measured on a vivo ROM (Android 14): with `default_input_method` pointing at the app's own IME
service, `am force-stop <pkg>` makes the system rewrite `default_input_method` to another
enabled IME (`com.vivo.ai.ime.nex/...` in the observed case) - the user's keyboard choice is
gone, and starting the app again does not bring it back:

```sh
settings get secure default_input_method     # dev.xduo.enote/...LazyIme
am force-stop <pkg> ; sleep 4
settings get secure default_input_method     # com.vivo.ai.ime.nex/...  <- rewritten
am start -n <pkg>/.MainActivity
settings get secure default_input_method     # still the vivo one
```

An IME lives in the app's own process, so killing the package removes the bound input-method
service and IMMS falls back; stock ROMs usually keep the setting and simply show no keyboard
until the IME returns, this one rewrites it. That is why "input-method apps keep their default
across updates" while this harness appeared to lose it on every install: the reset came from
the `am force-stop` in the install loop, not from `pm install`.

* `pm install -r` already stops the running process, so the extra `am force-stop` buys nothing;
  drop it and just `am start` afterwards.
* Do not reintroduce `am kill`/`force-stop` for "restart the UI": same effect on the IME.
* If the setting was already lost, restore it from inside the app (`Android.imeSetDefault()`
  via a `jseval` payload) or ask the user to tap 设为默认 - do not write `settings put secure
  default_input_method` from the shell: it needs `WRITE_SECURE_SETTINGS`, which the shell only
  has where the ROM grants it, and a silent write overrides the user's own choice.

## Launching

```sh
su -c "am force-stop com.example.myapp"
su -c "input keyevent KEYCODE_HOME"            # Android 14+: a background shell cannot start activities
su -c "am start -n com.example.myapp/.MainActivity"
```

* Android 14+ refuses activity starts from a background shell. Pressing HOME first makes the
  launcher the foreground task, then the start is accepted.
* With an `android:exported="true"` launcher activity you can also start it directly from a
  Terminal session; `termux-open` cannot carry extras.
* Some vendors open shell-started activities in a small freeform window (observed modes like
  `mWindowingMode=vivofreeform`, `mLastNonFullscreenBounds=Rect(...)`) or, on tablets in a
  desktop mode, in a resizable window. Then `input tap` coordinates and the app's own view
  coordinates differ in both axes. Set `android:resizeableActivity="false"` and derive tap
  points from the geometry the app logs (`getLocationOnScreen`), never from a guess.

## Multiprofile devices

`pm list users` can show more than one user (work profile, second space, "dual messenger").
An install lands in the current user; an uninstall without `--user` can silently do nothing
there. When a package seems stuck:

```sh
su -c "pm list users"
su -c "pm uninstall --user 0 com.example.myapp"
su -c "pm install -r -g --user 0 /data/local/tmp/app.apk"
```

## Do not let root create the app's data directory

Never `mkdir` under `/data/data/<pkg>` or `/data/user/0/<pkg>`. If root creates it, the app
silently fails to write SharedPreferences (`commit()` returns false, nothing in logcat) and
`pm install -r` does not fix the owner. The only cure is uninstall + install.

Writing a *file* inside the app's existing `files/` directory is fine - it inherits the
directory's label - but it must be `chmod 644` or the app cannot read it, and the write has to
happen in the global mount namespace (next section).

## A shadow `/data/data`

On some root setups (observed with KernelSU) a plain `su -c "ls /data/data"` shows only a
sandboxed subset, and a file written that way never reaches the app - while
`su --mount-master -c "cat /data/data/<pkg>/files/x"` shows the real thing. Both reads *and*
writes of app-private files go through `asroot_global` (`lib/root.sh`), which uses
`--mount-master` when the su binary supports it. Symptoms of getting this wrong: the hook file
"exists" but the app never reacts; the app's log file appears empty.

Related: `run-as` fails on userdebug ROMs (`run-as: /data/user has wrong owner`), and
`/sdcard/Android/data/<pkg>` is not readable from Termux on Android 11+.
