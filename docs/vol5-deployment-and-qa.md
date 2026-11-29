# Volume 5: Deployment & QA

> **Getting a game off your machine and onto someone else's, and proving it works when it gets there.**
> A month-long sprint gets you an engine. Shipping something a stranger can double-click takes a lot more work.

---

## 1. Standalone Exporter & Multi-Platform Packaging

### 1.1 Two Different Things Get Packaged

| What                  | Tool                                   | Output |
|-----------------------|----------------------------------------|--------|
| **Your game**         | Editor → Build overlay (`StandaloneExporter`) | Native app with an embedded runtime |
| **The editor itself** | `./gradlew packageEditor`              | `.app` / `.dmg` / `.pkg` / `.exe` / `.msi` / `.deb` / `.rpm` |

### 1.2 Game Exports

`StandaloneExporter` cooks the active project and stages a self-contained payload:

```
retro-engine.jar + dependency jars     LWJGL JNI + target-OS natives only
natives/                               MoltenVK (macOS)
Game_Data/<Name>.rproj                 project file: settings (startup scene rewritten to your choice) and
                                       the asset directory (UUIDs), so asset references resolve unchanged
Game_Data/Assets/                      scenes, scripts, materials, audio
Game_Data/Cooked/                      .rpack packages from RpackCooker
Game_Data/Mods/                        empty, with a README. Players drop mods here (Volume 4)
THIRD_PARTY_NOTICES.txt                engine and dependency notices, plus the Apache license
```

The Java heap limit comes from **Project Settings > Runtime** (`maxHeapMb`, 2 GB by default). It's fixed when the game
launches, so export again to apply a change.

`THIRD_PARTY_NOTICES.txt` is generated from the engine's `NOTICE.txt` and `LICENSE.txt`, and an export fails without
them. **Keep it with your game.** The list covers the engine only, so add notices for any assets or code you bring
yourself. OpenAL Soft is LGPL, and the file explains how it's used and where its source is.

The project's own dev `Mods/` folder is **never** shipped.

What `Game_Data/Assets/` leaves out:

- **Editor-only files**: internal editor resources, `*.tmp`, `*~`, `*.bak` (including autosave `.rscene.bak`
  files) and `*.swp`.
- **Raw meshes and textures that have a cooked `.rpack`**, since the runtime reads the package instead. **Rigged**
  meshes (any non-`.obj` source with a skeleton or clips) are the exception. Their source is kept, and the log
  prints `Keeping rigged source mesh`.

Everything else ships, including the `<Scene>.navmesh` files the NavMesh baker writes next to scenes (Volume 4
§1.5).

**What you get per platform:**

| Target  | Same-OS export (via `jpackage`)          | Without `jpackage` (cross-OS via `jlink` + target jmods, or a packaged editor with no JDK installed) |
|---------|------------------------------------------|--------------------------------------------------|
| macOS   | `.app` with embedded jlinked runtime      | `.app` bundle with script launcher |
| Windows | `.exe` launcher with embedded runtime     | Same `.exe` launcher with embedded runtime |
| Linux   | ELF launcher, plus **`.AppImage`** if `appimagetool` is on `PATH` | Script launcher |

> **Candid note:** game exports produce app images, **not** `.dmg` installers or `.tar.gz` archives. For a
> download, zip/tar the export folder yourself (`tar czf MyGame-linux.tar.gz MyGame/`), or wrap the `.app` with
> `hdiutil create`. macOS and Linux native launchers can only be built on their own OS. That's a `jpackage`
> limitation, not ours. Windows is the exception: the exporter assembles the same app image `jpackage` would, from
> the launcher in the target JDK's `jdk.jpackage.jmod` (or the copy in the packaged Windows editor).

**Windows Smart App Control.** Windows exports aren't signed. On a Windows 11 PC with Smart App Control on, the
prebuilt launcher used without `jpackage` (right-hand column above) was blocked from starting ("An Application
Control policy has blocked this file"), and the player only sees Windows' own notice. A launcher built by `jpackage`
on the same PC ran. So when the exporter uses the prebuilt launcher for a Windows target, the editor says so in a
warning dialog after the export. To get a `jpackage` launcher, export on Windows with JDK 25 installed and `JAVA_HOME`
set to it (the packaged editor's own runtime has no `jpackage`). Either way, try the game on a PC with Smart App
Control on before sharing it.

**Export errors.** A failed export shows its full reason in a native error dialog as well as the status line, which
cuts long messages off.

**Cross-OS target JDK.** Pick a folder with the target platform's `.jmod` files, either a JDK home containing
`jmods/` or a standalone jmods package. JDK 24+ builds such as Temurin leave `jmods/` out of the JDK download and
offer the jmods package separately.

Export options (`StandaloneExporter.Request`): executable name, target platform, startup scene, target JDK (only for
cross-OS builds), **`includeHaptics`**, and **`iconFile`**. Haptics adds SDL for gamepad rumble at a cost of a few MB. Without it,
vibration calls do nothing.

- **Haptics default.** The Build overlay pre-checks haptics when `projectUsesHaptics` finds a script that calls
  `vibrate` / `setVibration`, or a scene or prefab containing a Character Controller (its solver rumbles on jump and
  landing). An unreadable file counts as "uses haptics", so rumble is never dropped silently.
- **Application icon.** **APPLICATION ICON** defaults to `src/main/resources/icons/icon.(icns|ico|png)` for the
  target platform and is passed to `jpackage --icon` (embedded directly in the `.exe` when building for Windows
  without `jpackage`). macOS needs `.icns`, Windows `.ico`, Linux `.png`. The
  overlay warns about the wrong format, and the export fails with a clear error instead of shipping a broken icon.
- **Executable name.** 1 to 64 characters from `A-Z a-z 0-9 space _ . -`. It must start with a letter or digit
  and can't end with a dot.
- **Export folder.** Must be **outside** the project's `Assets/` folder, so the copy can't recurse into its own
  output.

The jlinked runtime contains only what the engine needs:
`java.base, java.desktop, java.logging, jdk.unsupported, jdk.zipfs, jdk.compiler` (javac, for scripts and mods).

**Mac signing (MAC SIGNING row).** By default a macOS export gets an ad-hoc signature, which Gatekeeper blocks on
other Macs when the game is downloaded straight from a browser. On macOS 15 and later the player opens it once, then
clicks **Open Anyway** in System Settings > Privacy & Security. On macOS 13 and 14, right-click > Open still works.
Games installed through Steam or the itch.io app usually aren't flagged at all.

Signing with a Developer ID removes the warning. The editor looks for "Developer ID Application" certificates in your
login keychain (you need a paid Apple Developer Program membership) and the row's CHANGE button cycles through:

- **AD-HOC**: the default; fine for your own Mac.
- **SIGN**: Developer ID signature with the hardened runtime and a secure timestamp (`MacSigning.sign`). It re-signs
  every dylib inside the jars (refreshing the `.sha1` files LWJGL checks them against), every loose Mach-O file, the
  embedded runtime and the app, with the JVM's entitlements (JIT, writable code memory, unsigned extracted libraries;
  the same set as `packaging/macos/entitlements.plist`). macOS still warns on first open until it is notarized.
- **SIGN + NOTARIZE**: also zips the app, submits it with `notarytool` (usually a few minutes), staples the ticket
  and runs a Gatekeeper check. It needs a keychain profile named `RetroEngine-notary`, made once with
  `xcrun notarytool store-credentials RetroEngine-notary --apple-id <id> --team-id <TEAMID>`. A rejection prints the
  `notarytool log` command that shows why.

> **Candid note:** signing has been checked end to end (the signature verifies, LWJGL's hash check passes, and the
> game starts and compiles scripts under the hardened runtime). Notarizing an exported game hasn't been run against
> Apple's service yet, because it needs a Developer ID certificate.

**JVM options in every export:** the project's heap size, `-XX:+UseG1GC` (pinned so low-memory machines don't fall
back to the Serial collector), crash logs and heap dumps in the OS log folder, and
`--sun-misc-unsafe-memory-access=allow` (LWJGL 3.4 still uses `sun.misc.Unsafe`; without it every launch logs a
warning).

**At start-up** exported games do this work on background threads, so later levels load without stopping:

- compile every script (`-Dretro.noPrecompile=true` turns this off),
- open the audio device (0.8 to 1 s on macOS) and decode every clip up to 4 MB,
- import every rigged model (`.glb`, `.gltf`, `.fbx`, `.dae`),
- read every scene file and its navmesh. Each read is handed to one level load, and the next read is queued at once.

A level loaded in the first few seconds waits only for the pieces it uses.

**Level loads.** When a level starts, `LevelPreloader` loads the meshes and textures of the new scene and of every
prefab in the project during the load frame (up to 3 s, then the rest streams in during play). Prefab assets stay
resident until the next level load, so the first spawn of each prefab type doesn't upload anything. The frame after
a load gets a normal 1/60 s time step, so the load time never shows up as a jump in physics or animation.

### 1.3 Asset Cooking

```bash
./gradlew cookAssets      # test project Assets/ → build/cooked/*.rpack via RpackCookerCli (also runs before ./gradlew run); -PcookProject=<dir> cooks another project
./gradlew compileShaders  # GLSL → SPIR-V (glslc) and, on macOS, .metal → .metallib (xcrun)
```

`compileShaders` runs the `compileVulkanShaders` and `compileMetalShaders` tasks.

If a mesh or texture has a cooked `.rpack`, the runtime never reads the raw source file.

### 1.4 Packaging the Editor

```bash
./gradlew packageEditor                                  # build/dist/RetroEngine(.app)
./gradlew packageEditor -PinstallerType=dmg              # dmg | pkg | msi | exe | deb | rpm
./gradlew packageEditor -PwinConsole                     # Windows build with a visible console
./gradlew notarizeEditor -PmacSignIdentity="Developer ID Application: Name (TEAMID)" -PinstallerType=dmg
```

`notarizeEditor` signs with hardened runtime, submits to Apple's notary service, staples the ticket and runs a
Gatekeeper check. It also signs the dylibs inside LWJGL's jars, which ship unsigned or ad-hoc signed. One-time setup:
`xcrun notarytool store-credentials RetroEngine-notary --apple-id <id> --team-id <TEAMID>`. To use a different
keychain profile name, pass `-PnotaryProfile=<name>`. Without `-PmacSignIdentity`, `packageEditor` ad-hoc signs the
app and warns that Gatekeeper will block it on other Macs.

---

## 2. Production Hardening & OS Logging

### 2.1 Logs Where the OS Expects Them

Packaged builds (`-Dretro.packaged=true`) have no visible console, so `Main` tees `stdout` and `stderr` to a file:

| OS      | Log folder |
|---------|-----------|
| macOS   | `~/Library/Logs/RetroEngine/` (also visible in Console.app) |
| Windows | `%LOCALAPPDATA%\RetroEngine\logs\` |
| Linux   | `$XDG_STATE_HOME/retroengine/` or `~/.local/state/retroengine/` |

- **File name:** `editor.log`, `game.log`, or **your executable's name** (`-Dretro.logName`), so two exported games
  never share a log.
- **One rotation:** the previous session moves to `<name>.log.1` at launch. The run that crashed is always kept
  when the player relaunches.
- **File first, console second.** If the console is gone (`javaw`, a Finder launch), writes to it fail silently
  while the file write still succeeds.
- **Uncaught exceptions on any thread** are logged with the thread name, and fatal loop errors are logged *before*
  `shutdown()` runs.
- **JVM crashes** (usually a graphics driver) write `<name>_crash_<pid>.log` to the same folder. On Linux that's always
  `~/.local/state/retroengine/`, because launch options can't read an unset `XDG_STATE_HOME`.
- **Running out of memory** writes `<name>_oom.hprof` there. The JVM never overwrites this file, so one player's disk
  holds at most one dump. Delete it to allow another.

When a player reports a crash, ask for `<name>.log.1` and any `<name>_crash_*.log`.

Engine code logs through `com.retro.engine.core.Log`: `Log.info("Tag", "message")`, with `debug`, `warn` and `error`
alongside it. Choose the threshold with `-Dretro.log=debug|info|warn|error`. Older code still prints directly to
`System.out`, and both reach the same log.

### 2.2 Hardening Already in Place

| Failure                                  | Mitigation |
|------------------------------------------|------------|
| Script throws                            | That script instance is disabled. Everything else runs (Volume 1) |
| Scene update throws in the editor        | Play stops and the editor stays open with unsaved work |
| Bad shader edit                          | Previous pipelines stay live (Volume 3) |
| UBO layout drift                         | `ExceptionInInitializerError` at class load (Volume 3) |
| Mod init throws / bad `.rpatch` op       | Mod unloaded + dependents / op skipped (Volume 4) |
| Long frame / debugger break              | `dt` clamped to 0.1 s, physics capped at 6 steps |
| NVIDIA `VkInstance` stack overflow       | LWJGL `MemoryStack` raised to 1 MB before any thread starts |
| Crash mid-write of pipeline cache        | Atomic write. Validated against device UUID on load |
| GPU lacks Vulkan 1.3 / Metal 3 features  | Clear startup error naming the missing feature. macOS falls back from Metal to MoltenVK |
| More than 2,048 skinned entities / unanimated rig | Drawn in bind pose through the skinned pipeline, never with the wrong vertex stride (Volume 3 §2.2) |
| No audio device / no `ALC_EXT_EFX`       | Audio calls become no-ops. Reverb zones switch off (Volume 1 §4) |
| `loadScene` with a bad path              | Transition aborted before the running scene is torn down (Volume 1 §1.4.1) |
| Script leaves a bus muted / input suspended | Stop resets the runtime mixer layer and `CharacterController.inputEnabled` |
| Editor crashes between saves             | `AutoSaveSystem` writes `[Scene].rscene.bak` every 5 minutes when there are changes, keeping the last 5 (Volume 2 §1.6) |
| Crash, full disk or bad component during a save | Saves are atomic, so the existing file is untouched, and a dialog reports the failure (Volume 1 §2.3) |
| Scene file damaged or from a newer engine | Detected by checksum and version. The open scene stays, and the file can't be saved over (Volume 2 §1.6) |
| Mod removed from a project                | Its components load as `Missing: <type>` and keep their data through saves |
| Exported game can't load its data or startup scene | A **Could not start** dialog names the problem and the log file. Exits with code 2 instead of showing an empty scene |
| A level fails to load mid-game            | A **Level error** dialog. The game stays on the scene it had (one dialog at a time) |
| Uncaught crash                            | A **Crash** dialog with the error and the log path. The editor backs up the unsaved scene to `.rscene.bak` first |
| GPU lost (driver crash or reset)          | A plain dialog, an editor scene backup, exit code 4 (Volume 3 §1.5) |
| Mod with code that the player hasn't allowed | Asks first, **No** by default (Modding Guide, Security) |

---

## 3. QA Verification Checklist & Benchmark Protocols

### 3.0 Automated Tests

`./gradlew test` runs the JUnit suite in `src/test/` with no window or GPU, and CI runs it on macOS, Windows and Linux
(`.github/workflows/ci.yml`). It covers physics, the simulation's allocation budget, `ComponentSchema`, scene
saving and loading, `.rpatch`, the mod VFS, `.rmod` packages, and compiling every shipped script with the runtime script compiler. It also
creates each project template and plays it for 300 frames in a separate process with `--headless --frames`
(Volume 1 §1.4). It can't see anything that needs a GPU, a window or a person, so the manual checklist below is still the gate for merging
into `main`.

Three parts of the suite work differently from a normal test:

- **`@KnownIssue`.** The test describes correct behavior the engine doesn't have yet. It reports as skipped with the
  reason. Once it passes, **the build fails** until you remove the annotation, so every fix leaves a regression test
  behind. Only assertion failures count as expected. Any other exception is a real failure.
- **Binary layout.** `ComponentSchemaTest` compares every persisted field with
  `src/test/resources/component-binary-layout.txt`, which enforces the rule in Volume 1 §2.3. If you added a field on
  purpose, gate it with `since` / `prefabSince`, then copy `build/component-binary-layout.actual.txt` over that file.
  Otherwise, undo the change.
- **`perf` tag.** Timing tests are too noisy for shared CI machines. Run them with `./gradlew perfTest` on a quiet
  machine.

### 3.1 Pre-Merge Checklist

Run on **at least one Metal host and one Vulkan host** (Windows/Linux, or macOS with `--vulkan`).

**Boot & Core**
- [ ] `./gradlew run` launches the editor. The log shows the expected backend and device name.
- [ ] `--runtime` and `--headless` both start and exit cleanly.
- [ ] No `ExceptionInInitializerError` (alignment guards) in the log.

**Editor**
- [ ] Re-dock every panel (stack + split on all four sides), then reset the layout.
- [ ] Type into an Inspector field, including Backspace, then press Enter: **the selected entity must not be
      deleted** and the gizmo mode must not change.
- [ ] RMB + WASDQE flies. W/E/R without RMB switches gizmo mode.
- [ ] Translate / rotate / scale with snapping on, then with Cmd/Ctrl held. Undo/redo each.
- [ ] Collider wireframes show the expected colors (solid / selected / trigger, grounded / airborne).
- [ ] Edit an `int` field (e.g. a spline's RESOLUTION) by dragging and by typing. Undo restores it.
- [ ] Drag spline knots and Bezier handles. One undo reverts the whole drag. Alt+LMB still orbits over a knot.
- [ ] Open a deliberately damaged `.rscene`: the dialog appears, the open scene stays, and saving over that file is refused.
- [ ] *Project Settings*: switch Blinn-Phong ↔ Gouraud, change a bus volume, CANCEL restores, SAVE persists.

**Simulation & Scripting**
- [ ] Play → Stop restores the scene exactly (positions, disabled scripts re-enabled).
- [ ] Edit a script during Play: it hot-reloads. Introduce a syntax error: the old version keeps running.
- [ ] Throw from `onUpdate`: only that script stops and the console shows a trimmed trace.
- [ ] Rigid bodies come to rest. Triggers fire Enter/Exit once each. Raycasts hit what they should.
- [ ] Characters climb steps up to `stepOffset` without ramps.
- [ ] Bake a NavMesh, then Play: agents reach their destination, stop within `stoppingDistance`, and climb stairs.
      Reopen the scene and confirm the `.navmesh` reloads.
- [ ] A `SplineFollower` runs in every wrap mode. The First Person Example's opening cutscene suspends player
      input and gives it back.
- [ ] `crossFadeAnimation` blends with no pop, including when interrupted mid-fade.
- [ ] A VOICE clip ducks BGM. A reverb zone is audible when entered. Stop un-mutes any bus a script muted.

**Rendering**
- [ ] Run with `--vulkan --gpu-debug` (below) and read the `[GpuDebug]` lines in the log. There should be no new
      errors.
- [ ] Open `src/test/resources/TestProject` as a project and press Play: `Assets/Scenes/RenderCheck.rscene` tours 1,600 cubes, ground shadows and
      a worst-case floor, and shows what to check at each stop. Run it on Metal and again with `--vulkan`.
      `RenderCheckScene` in `src/test/java` generates the scene.
- [ ] Shadows, point/spot lights and skinned meshes render identically on Metal and Vulkan.
- [ ] Particles (additive and alpha, textured and untextured) and Main Camera post FX match on both backends.
      Post FX is off in the editor fly camera.
- [ ] Edit a shader: it hot-reloads. Break it: the previous pipeline stays.
- [ ] Resize the window and Scene tile: no stretching, and picking stays pixel-accurate.

**Modding**
- [ ] `ModSDK/StarterPack/example_mod` loads with `--mods`: overlay, patch, and component all apply.
- [ ] A broken `mod.json` skips only that mod. A missing dependency disables its dependents.
- [ ] Scene saving is disabled under `--mods`.
- [ ] In Creation Kit mode, drag a vanilla spline's knots and save. The `.editor.rpatch` holds a Base64
      `splineData`, the path replays on reload, and re-saving without changes doesn't add an operation.

**Export**
- [ ] Export for the host OS. Launch it on a machine **without a JDK installed**.
- [ ] The custom icon appears, and a wrong-format icon is rejected with a clear error.
- [ ] A scene with agents navigates in the export (its `.navmesh` shipped).
- [ ] The log appears in the OS log folder. Force a crash, relaunch, and confirm `.log.1` holds the crash.
- [ ] `--no-mods` disables mod loading in the exported game.

### 3.2 Benchmark Protocol

Repeatable numbers need a repeatable setup:

1. **Environment.** Release build (`packageEditor` or an export), not `gradle run`. Plugged in, high-performance
   power mode, no screen recording. Record OS, GPU, driver, and backend.
2. **Warm-up.** Let the scene run **60 seconds** before measuring, so JIT compilation (C2) and asset streaming
   settle.
3. **Scenes.** Use the committed scenes in `src/test/resources/TestProject/Assets/Scenes/`. `BenchmarkScenes` in
   `src/test/java` generates them, and `./gradlew test` runs each one headless so they keep loading:
   - *Empty* (`BenchEmpty`): camera + sun. This is the floor cost of the loop.
   - *Static load* (`BenchStatic`): 1,000 meshes, 1 material. Tests draw submission.
   - *Light load* (`BenchLights`): 32 point + 8 spot lights. Tests the lighting path.
   - *Physics load* (`BenchPhysics`): 500 dynamic boxes dropped on a plane. Tests the solver and broadphase.
   - *Skinning load* (`BenchSkinning`): 64 animated skinned characters.
   - *Particle load* (`BenchParticles`): 32 systems (the per-frame batch cap) × 4,096 particles, half additive, half
     alpha.
   - *Navigation load* (`BenchNavigation`): 100 `NavMeshAgent`s re-pathing across a baked mesh. `findPath` must not
     allocate.
4. **Capture.** Run the game with `--bench`, which warms up, measures, logs one `[Bench]` line and exits:

   ```bash
   --runtime --project <dir> --scene Assets/Scenes/BenchStatic.rscene --bench 60 --bench-warmup 60
   ```

   Report the **median and 99th percentile frame time**, not average FPS. The line also gives the average milliseconds
   per loop phase. Frame time includes the wait for vsync, so 16.67 ms means the frame made its deadline.
5. **GC check.** Run with `-Xlog:gc:file=gc.log`. In a steady-state scene, **any young-generation GC during the
   capture window is a regression** against the zero-allocation goal. Track down the allocation with JFR
   (`-XX:StartFlightRecording`, *Allocation by Class*).
6. **Compare backends.** On macOS, run each scene on Metal and again with `--vulkan`. A gap of more than 15%
   between backends on the same hardware is worth investigating.

**Live timing.** <kbd>F3</kbd> shows the same figures over the viewport in the editor. In a game, start with
`--frame-stats`, which shows the overlay and turns F3 on. These are CPU timings: `RENDER` includes any wait for the GPU,
and there are no GPU timers yet.

**Vulkan validation.** `--gpu-debug` turns on the Khronos validation layer and logs each distinct problem once, with
totals at shutdown. It needs the [Vulkan SDK](https://vulkan.lunarg.com). Without it, the engine warns and runs
normally. On a Mac with more than one Vulkan driver installed, choose MoltenVK with
`VK_DRIVER_FILES=/usr/local/share/vulkan/icd.d/MoltenVK_icd.json`. Metal has its own validation, enabled with
`MTL_DEBUG_LAYER=1 MTL_SHADER_VALIDATION=1` in the environment.

At 1.0rc, RenderCheck and the Skinning, Particles, Lights, Navigation and Physics benchmark scenes report no
validation errors or warnings on MoltenVK. MoltenVK's message about blending on the pick target is its own bug (the
pick pipelines never blend) and is filtered out. Metal's API and shader validation report nothing on RenderCheck,
Skinning, Particles and Lights.

**Slow frames.** `-Dretro.logSlowFrames=<ms>` logs every frame slower than that, split into the same phases as the F3
overlay (POLL, UPDATE, SUBMIT, RENDER, PRESENT, PACE). A long UPDATE is scripts, physics or a level load; a long RENDER
is waiting on the GPU or the display; a long POLL is the OS window event pump.

**GPU loss.** `--simulate-gpu-loss <frames>` makes either backend report a lost device after that many frames. The game
should show the "graphics card stopped responding" dialog and exit with code 4. The editor should also back up an
unsaved scene to `.rscene.bak`. See Volume 3, section 1.5.

> The target is a **flat 16.67 ms** frame line with **no GC spikes**. If you see sawtooth heap growth in the
> console, the frame loop is allocating somewhere.
