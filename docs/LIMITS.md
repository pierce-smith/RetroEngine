# RetroEngine 1.0 Limits

What the engine can't do yet, and what it only does up to a fixed size, as of 1.0rc. The per-frame caps below log one
warning the first time a scene goes over them, so a player's log says why something vanished. Timings come from an
Apple Silicon Mac, on Metal and on Vulkan (MoltenVK).

## Per-frame rendering caps

| What | Limit | Over the limit |
|---|---|---|
| Point lights | 32 | Extra lights aren't drawn (first come, first served). One warning |
| Spot lights | 8 | Same |
| Directional lights | 1 (the sun) | Only the first one is used |
| Animated (skinned) characters on screen | 2,048 | Buffers start at 256 and grow as needed. Extra ones are drawn in their bind pose. One warning |
| Bones per skeleton | 128 | Vertex weights on bones past the 128th are dropped on import, with a warning. Those bones still move their children |
| Visible particle systems | 32 | The farthest ones aren't drawn. One warning |
| Decals | 256 by default | The oldest is removed |
| Shadow map | One 2048 x 2048 map, no cascades | Shadows get softer as the view widens |
| One-shot sounds playing at once | 32 | The oldest is cut off |

## Rendering features not in 1.0

Translucency sorting, MSAA, anisotropic filtering, compressed textures, instancing, a skybox, shadow cascades, LOD and
PBR. These are planned for 1.0.x and 1.1.

## Performance

- 1,000 static meshes: median 2 to 3 ms, p99 12 to 15 ms per frame on both backends, and no garbage collection
  during a 10 s capture.
- Characters piled on one spot: 0.8 ms per frame for 200, 6 to 8 ms for 1,000.
- Navigation: each path costs about 0.2 to 0.8 ms on a mesh of a few thousand polygons. At most 8 paths are planned
  per frame. Agents that ask on the same frame keep their old path and are served round-robin over the next frames.
- Path length: 64 corners. Longer routes are continued from the last corner when the agent reaches it.
- Script compile: 30 to 80 ms per script. Exported games compile all scripts in the background at start-up (about
  3 s for a dozen); a level that loads before that finishes waits for the scripts it uses.
- Audio device start-up: 0.8 to 1 s on macOS, done in the background when the game starts.
- Level loads: the frame that swaps levels takes about 35 ms in a small arena, mostly the game's own `onStart`
  code. It falls on the cut, and the next frame gets a normal time step, so nothing jumps. Scenes, navmeshes, rigs,
  audio clips and scripts are prepared in the background at start-up, and the new level's meshes and textures (plus
  every prefab's) are uploaded during that frame, so play after the cut runs at full frame rate.
- Prefab assets stay loaded until the next level load. A project whose prefabs use more textures than fit in memory
  should split them across levels.
- Run with `-Dretro.logSlowFrames=20` to log which part of any frame over 20 ms took the time.

## Platforms

- **macOS** (Apple Silicon, macOS 13+): first-class. Exported games are ad-hoc signed unless you export with a
  Developer ID certificate (see Volume 5 §1.2). On other Macs an ad-hoc game is blocked until the player allows it (see
  Volume 5 §1.2).
- **Windows** (Vulkan 1.3): supported. Exported games aren't signed. A game exported without a JDK (the downloaded
  editor with no JDK 25 and JAVA_HOME, or an export made on another OS) uses a prebuilt launcher, which Windows 11's
  Smart App Control blocked from starting on our test PC. The editor warns after such an export. Exporting on Windows
  with JDK 25 and JAVA_HOME set builds the launcher with jpackage instead, which ran there (Volume 5 §1.2).
- **Linux**: experimental. CI runs the tests, but it hasn't run on real hardware. Wayland ignores the window icon.

## Scripting and API

- Only types marked `@PublicApi` are covered by the compatibility promise (see Volume 6, "What Scripts Can Rely
  On"). `@Experimental` types may change in a minor release.
- Spawned prefabs can't be handed data directly; use inspector overrides, events, or a shared script.
- Runtime entity IDs are random, so two machines can't agree on them yet. Networking (1.1) will change this.
- Input is read inside the physics step with one owner (the first character with its own camera). There is no
  per-character input split yet.

## Robustness

- GPU device loss (driver reset, eGPU unplugged) is detected on both backends: the editor backs up the scene, shows a
  dialog and exits. The game is not recovered in place.
- Mods with code (`.java`, `.class`, `.jar`) ask the player before they load. Mods are trusted code once allowed.
