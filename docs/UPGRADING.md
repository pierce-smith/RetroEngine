# Upgrading to RetroEngine 1.0

Projects from every beta open in 1.0. The test suite loads files written by each released build (`beta`, `beta1`,
`beta3`, `beta4`, `beta5`) and checks that nothing is lost. Back up your project first anyway.

## From Beta 5 to 1.0rc

No file format changed. Behavior changes:

- **Navigation.** At most 8 paths are planned per frame. When many agents call `setDestination` on the same frame, the
  rest keep following their current path and get their new one over the next few frames. `pathPending` stays true
  until then. Before, all paths were planned at once, which could freeze a frame for 25 to 90 ms with 100 agents.
- **Texture filtering.** Distant textures now blend instead of flickering. Nearest filtering still keeps texels as hard
  squares up close, but shrunk textures always blend within and between mips, and each mip level is built with a softer
  filter. Fine patterns on far floors and walls fade to their average color instead of crawling. Both backends now
  pick the same mip level.
- **Exported games** compile their scripts in the background at start-up and open the audio device in the
  background, so later levels load without a long pause. Run with `-Dretro.noPrecompile=true` to turn the script
  part off when diagnosing a compile problem. Rigged models (`.glb`, `.gltf`, `.fbx`, `.dae`) are also imported in the
  background at start-up, so the first spawn of a rigged prefab doesn't pause the game. Audio clips up to 4 MB are
  decoded and scene files and navmeshes are read in the background too.
- **Level loads.** The new level's meshes and textures, and those of every prefab in the project, load during the
  level-load frame instead of streaming in over the next second. Prefab assets then stay loaded until the next level
  load. The first frame after a load gets a normal 1/60 s time step instead of the whole load time.
- **Garbage collector.** The editor and exported games now use G1 explicitly instead of whatever the JVM picks.
  Re-export your game to pick this up.
- **Mac signing.** The export dialog has a MAC SIGNING row. With a Developer ID certificate in your keychain you can
  sign, or sign and notarize, so the game opens on other Macs without a warning. See Volume 5 §1.2.
- **Skinning limits.** A skeleton can have 128 bones (was 64), and a frame can draw 2,048 animated characters (was
  64). Models re-import from their source files when loaded, so there's nothing to do for the new bone limit. Mods
  packed before this change are the exception: their pre-cooked meshes already had weights past bone 64 removed.
  Repack them to get those bones back.
- **Vulkan frames in flight.** Vulkan now keeps three frames in flight, like Metal, so the CPU no longer waits for the
  GPU every frame. Nothing to change in your project.
- **Script classes.** A script used both by entities placed in a scene and by a prefab was compiled twice, into two
  classes, so its static fields weren't shared between the placed and the spawned copies. They now share one class,
  compiled once. If a script relied on the split (two separate static counters, say), give each side its own field.
  A prefab's `Assets/...` script path also now always means the open project's file, instead of possibly another
  script with the same file name elsewhere under `Assets/`.
- **Warnings.** Going over the animated-character cap or the 32 visible particle systems now logs one warning instead
  of nothing. See [LIMITS.md](LIMITS.md).

## From Beta 4 to Beta 5

- **Formats.** Scenes are written as v12, prefabs as v10, project settings as v10. Older files load and are rewritten
  in the new format on the next save. Beta 5 can't open files saved by a later version.
- **Script compiler.** Scripts compile with javac, so the full Java language works (records, `var`, switch patterns).
  Janino-only quirks are gone. Scripts keep the `.java` extension.
- **Color space.** New projects use Linear lighting. Existing projects keep Gamma, so they look the same. Switching an
  old project to Linear (Project Settings, RUNTIME tab) changes how lights look and may need retuning.
- **Saves.** Script save data moves to the OS's folder (macOS `~/Library/Application Support/<game>`, Windows
  `%APPDATA%\<game>`, Linux `~/.local/share/<game>`). Beta 4 saves in `~/.retroengine/saves/` are copied over on first
  load and left in place. Use `ScriptSaveData.getSaveFolder()` instead of building paths yourself.
- **Public API.** Only types marked `@PublicApi` are promised to keep working. If a script used something else,
  Volume 6, "What Scripts Can Rely On" lists the replacements.
- **Mods.** Mods built for another major engine version are refused. Mods that contain code ask the player before
  they load. Headless servers need `--trust-mods`.
- **Fonts.** Game UI defaults to the bundled TeX Gyre Heros font instead of the system font, so text looks the same on
  every OS. Set a font on a UIText or UIButton to change it.
- **Animation.** Non-looping clips hold their last frame instead of snapping back to the bind pose.
- **Errors.** A game whose startup scene fails shows a "Could not start" dialog and exits with code 2, instead of
  showing an empty scene.

## From Beta 3 and earlier

Open the project in the editor once. It migrates `ProjectSettings.bin` and the asset database to `<Project>.rproj`
(keeping `.bak` copies) and rewrites `.prefab.bin` prefabs as `.rprefab` on save. Exported games read old projects
in place and never write to them, but re-exporting from the current editor is recommended.
