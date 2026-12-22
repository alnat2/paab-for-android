---
name: android-verification
description: End-to-end Android verification workflow for paab-for-android in the VirtualBuddy VM environment. Covers connecting to the host Android Emulator over ADB_SERVER_SOCKET, running real Room in-memory and Media3 PlaybackService connectedDebugAndroidTest suites, Compose UI playback checks, and verifying changes before commit/push. Use whenever writing or running tests, verifying playback/database/UI fixes, or checking emulator availability.
---

# paab Android Verification Skill

Follow this runbook whenever verifying code changes in `playback/`, `data/`, `ui/`, `share/`, or `app/build.gradle.kts`.
Compiles-only or mocked-JVM-only checks are **not** sufficient acceptance evidence for runtime behavior.

---

## 1. Connecting to the Emulator from VirtualBuddy VM

The emulator runs on the **Mac host**, while this agent runs inside the **VirtualBuddy VM**. Pick the ADB server address the VM can reach:

```bash
# 1. Try host ADB server socket first (VirtualBuddy NAT gateway is 192.168.64.1):
ADB_SERVER_SOCKET=tcp:192.168.64.1:5037 adb devices -l
# 2. If unreachable (e.g. bridged VM networking or NAT host isolation), try the Mac host LAN IP (current host LAN IP is 192.168.0.201; verify with `ipconfig getifaddr en0` on the host):
ADB_SERVER_SOCKET=tcp:192.168.0.201:5037 adb devices -l
# 3. Or replace with your current <MAC_HOST_LAN_IP>:
ADB_SERVER_SOCKET=tcp:<MAC_HOST_LAN_IP>:5037 adb devices -l
# 4. If all host sockets are refused and adb runs on the same machine as this agent (VM-local), fall back to localhost.
#    This does NOT reach a Mac-host adb that listens only on 127.0.0.1:
ADB_SERVER_SOCKET=tcp:127.0.0.1:5037 adb devices -l
# 5. Check boot state using THE SAME socket that reported the device:
ADB_SERVER_SOCKET=tcp:192.168.0.201:5037 adb shell getprop sys.boot_completed
#    If you connected via 192.168.64.1, another <MAC_HOST_LAN_IP>, or localhost, replace the address here.
```

*(Important: Do not rely on `ANDROID_ADB_SERVER_HOST` — newer `adb` builds ignore it. Use `ADB_SERVER_SOCKET=tcp:192.168.64.1:5037`, `ADB_SERVER_SOCKET=tcp:192.168.0.201:5037`, or `ADB_SERVER_SOCKET=tcp:<MAC_HOST_LAN_IP>:5037` for a Mac-host adb; fall back to `ADB_SERVER_SOCKET=tcp:127.0.0.1:5037` only when the adb server runs locally inside the VM. For raw `adb` commands use `adb -H 192.168.64.1` / `adb -H 192.168.0.201` / `adb -H <MAC_HOST_LAN_IP>` (host socket) or `adb -H 127.0.0.1` (localhost fallback). Because AGP `ddmlib` ignores `ADB_SERVER_SOCKET` for `./gradlew connectedDebugAndroidTest`, use `./scripts/run-emulator-tests.sh` inside the VM to build, install, and execute `AndroidJUnitRunner` over `ADB_SERVER_SOCKET`. Note that `./scripts/run-emulator-tests.sh` auto-probes local `adb`, `tcp:192.168.64.1:5037`, and `tcp:192.168.0.201:5037` when `ADB_SERVER_SOCKET` is unset; if your host uses a different `<MAC_HOST_LAN_IP>`, `export ADB_SERVER_SOCKET=tcp:<MAC_HOST_LAN_IP>:5037` or prefix `./scripts/run-emulator-tests.sh` with it.)*

If **all** sockets are refused / no device is listed on any of them, **stop and ask the user** to run these commands on the Mac host (and do not fake verification with unit mocks):

### Host Mac commands (for user / host terminal)

```bash
# 1. Kill any local adb daemon (e.g. started by Android Studio) that binds only localhost:
killall -9 adb

# 2. Start adb listening on all interfaces on port 5037 (keep macOS firewall active on bridged LANs and run `adb kill-server` when done):
~/Library/Android/sdk/platform-tools/adb -a -P 5037 start-server

# 3. Verify adb is listening on *:5037:
lsof -nP -iTCP:5037

# 4. Launch emulator in background without blocking the terminal:
# Option A (background, with GUI window):
nohup ~/Library/Android/sdk/emulator/emulator -avd Pixel_9 >/tmp/emulator.log 2>&1 &

# Option B (completely headless, no foreground window):
nohup ~/Library/Android/sdk/emulator/emulator -avd Pixel_9 -no-window -no-audio >/tmp/emulator.log 2>&1 &
```

Wait for boot before running tests — run **from the VM**, using the same socket that reported the device:
```bash
ADB_SERVER_SOCKET=tcp:192.168.64.1:5037 adb wait-for-device shell 'while [ -z "$(getprop sys.boot_completed)" ]; do sleep 1; done'
# If you connected via <MAC_HOST_LAN_IP> or the localhost fallback instead, replace 192.168.64.1 with that address above.
```

Stop the host emulator (and stop the `-a` adb daemon if no longer needed) when tests are finished — run **from the VM**, using the same socket:
```bash
ADB_SERVER_SOCKET=tcp:192.168.64.1:5037 adb -s emulator-5554 emu kill
# If you connected via <MAC_HOST_LAN_IP> or the localhost fallback instead, replace 192.168.64.1 with that address above.
```

---

## 2. Standard Verification Commands

Always run verification from the **repository root**:

### Full / Baseline E2E + Unit + Lint Gate (before `git push` when app code changed)
```bash
# Enable standard repository git pre-push hook once per clone:
git config core.hooksPath .githooks

./gradlew testDebugUnitTest lintDebug lintRelease assembleDebug assembleDebugAndroidTest
# Core Room/Playback/UI baseline gate (writes interim baseline stamp while legacy androidTest failures remain;
# if using <MAC_HOST_LAN_IP> instead of 192.168.64.1, export or prefix ADB_SERVER_SOCKET=tcp:<MAC_HOST_LAN_IP>:5037):
./scripts/run-emulator-tests.sh --baseline
# Or full unfiltered suite (writes full stamp when all androidTest pass):
./scripts/run-emulator-tests.sh
# Optional direct pre-push gate check before `git push` (always pass `< /dev/null`
# so non-TTY/unclosed pipes do not block waiting for git hook ref lines on stdin):
python3 scripts/verification_gate.py --check-pre-push < /dev/null
```

> **Destructive test warning:** Instrumentation tests such as `AudiobookPlaybackE2ETest` call `database.clearAllTables()` and clear settings on `com.paab.app.test` in `@Before` and `@After`. Run only against an emulator or dedicated test device where debug/test app data may be wiped.

### Targeted Android Instrumentation Test (while iterating on a specific fix)
```bash
# Prefix or export ADB_SERVER_SOCKET=tcp:<MAC_HOST_LAN_IP>:5037 when using the Mac host LAN IP:
./scripts/run-emulator-tests.sh com.paab.app.playback.AudiobookPlaybackE2ETest
```

### Production Release Build
- Note: `assembleRelease` requires private signing credentials (`PAAB_RELEASE_*`) via environment variables or untracked `local.properties`. Without those credentials, run `./gradlew compileReleaseKotlin lintRelease` for release compilation/lint checks, and configure `PAAB_RELEASE_*` whenever building a signed `com.paab.app` APK.
- Before pushing app code changes to `main`, increment `versionCode` (+1) and patch `versionName` once per logical push (`.agents/rules/versioning.md`).

---

## 3. Writing Useful Tests (Instead of Fragile Mocks)

1. **Real Room DB for DAO & Repository tests (`androidTest`)**
   - Use `Room.inMemoryDatabaseBuilder(context, PaabDatabase::class.java).allowMainThreadQueries().build()`.
   - Test real `@Query` SQL (`isAvailable = 1`, `JOIN` order, `ON DELETE CASCADE`, `CHECK` constraints, transactions in `PlaylistRepository`).
   - Do **not** add new `Fake*Dao` classes that re-implement SQL in Kotlin lists.

2. **Real `PlaybackService` + `ExoPlayer` + `MediaController` (`androidTest`)**
   - Generate or copy a valid tiny WAV/MP3 audio file into app-private storage (`filesDir`) so `ExoPlayer` performs real decoding and state transitions (`STATE_READY`, `isPlaying`, `STATE_ENDED`), rather than mocking `Player`.
   - Always test the real boundary bugs:
     - stale `settings.activeEpisodeId` (pointing to a deleted/completed podcast episode) when an audiobook is in `playlist_items`;
     - cold/idle Play from `HomeScreen` (`onPlayToggle`) and `MiniPlayer` when `ExoPlayer` has 0 items;
     - `onPlayerError` marking a missing track unavailable vs rescan restoring it;
     - chapter switching (`ChaptersModal` -> `CUSTOM_COMMAND_PLAY_ITEM`).

3. **Keep JVM unit tests focused**
   - Reserve `src/test/` for pure algorithms and state logic without Android/SQL dependencies (`NaturalOrderComparator`, `SlidingWindowResolver`, pure formatting/validation).
