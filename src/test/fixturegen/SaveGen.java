package com.retro.engine.save;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * The {@code .rsave} fixture, for tags from beta5 on. Lives in the save package because the file format is
 * package-private. Every value tag, every component change kind, spawns, destroyed ids and script state are set;
 * the {@code .expected} file is what the same build read back.
 *
 * args: outDir tagName
 */
public class SaveGen {
    public static void main(String[] args) throws Exception {
        Path out = Path.of(args[0]);
        String tag = args[1];
        SaveData data = new SaveData();
        data.scenePath = "Assets/Scenes/Level2.rscene";
        data.displayName = "Chapter 2 – Docks";
        data.savedAtMillis = 1_763_600_000_123L;
        data.playTimeSeconds = 4321.625;
        data.values.set("coins", 1250).set("difficulty", "hard").set("tutorialDone", true).set("volume", 0.75f);

        SceneState level = new SceneState();
        level.destroyedIds.add("crate_07");
        level.destroyedIds.add("guard_2");
        SceneState.Spawn spawn = new SceneState.Spawn();
        spawn.prefabPath = "Assets/Prefabs/Barrel.rprefab";
        spawn.name = "Barrel (1)";
        spawn.meshPath = null;
        spawn.ids.add("barrel_a");
        spawn.ids.add("barrel_a_lid");
        level.spawns.add(spawn);

        SceneState.EntityChange door = new SceneState.EntityChange();
        door.id = "door_1";
        door.name = "Door (open)";
        door.parentId = "house";
        SceneState.ComponentChange changed = new SceneState.ComponentChange();
        changed.kind = SceneState.ComponentChange.Kind.CHANGED;
        changed.type = "Transform";
        changed.index = 0;
        changed.properties.put("rotY", 90.5f);
        changed.properties.put("layer", 3);
        changed.properties.put("visible", false);
        changed.properties.put("tag", "opened");
        changed.properties.put("cleared", null);
        changed.properties.put("extras", Map.of("k", "v"));
        changed.properties.put("blob", new byte[] { 1, 2, 3, -1 });
        door.components.add(changed);
        SceneState.ComponentChange added = new SceneState.ComponentChange();
        added.kind = SceneState.ComponentChange.Kind.ADDED;
        added.type = "AudioSource";
        added.index = 1;
        added.properties.put("volume", 0.5f);
        door.components.add(added);
        SceneState.ComponentChange removed = new SceneState.ComponentChange();
        removed.kind = SceneState.ComponentChange.Kind.REMOVED;
        removed.type = "BoxCollider";
        removed.index = 2;
        door.components.add(removed);
        SceneState.ScriptState script = new SceneState.ScriptState();
        script.index = 0;
        script.scriptName = "DoorScript";
        script.fields.set("open", true).set("speed", 2.5f);
        script.custom.set("openedBy", "player");
        door.scripts.add(script);
        level.entities.add(door);
        data.levels.put("Assets/Scenes/Level1.rscene", new SceneState());
        data.levels.put(data.scenePath, level);

        Path file = out.resolve("save-" + tag + ".rsave");
        Files.write(file, SaveFileFormat.write(data));
        Files.writeString(Path.of(file + ".expected"), describe(SaveFileFormat.read(Files.readAllBytes(file))));
        System.out.println(tag + ": save written");
    }

    /** Same text as TaggedSaveFormatsTest.describe. */
    static String describe(SaveData d) {
        StringBuilder sb = new StringBuilder();
        sb.append("V|scene=").append(d.scenePath).append('\n');
        sb.append("V|name=").append(d.displayName).append('\n');
        sb.append("V|savedAt=").append(d.savedAtMillis).append('\n');
        sb.append("V|playTime=").append(d.playTimeSeconds).append('\n');
        sb.append("V|values=").append(new java.util.TreeMap<>(d.values.asMap())).append('\n');
        for (Map.Entry<String, SceneState> l : d.levels.entrySet()) {
            String p = "L|" + l.getKey() + "|";
            SceneState s = l.getValue();
            sb.append(p).append("destroyed=").append(s.destroyedIds).append('\n');
            for (SceneState.Spawn sp : s.spawns) {
                sb.append(p).append("spawn|").append(sp.ids).append('=').append(sp.prefabPath).append(',').append(sp.name).append(',').append(sp.meshPath).append('\n');
            }
            for (SceneState.EntityChange e : s.entities) {
                String ep = p + "E|" + e.id + "|";
                sb.append(ep).append("entity=").append(e.name).append(',').append(e.parentId).append('\n');
                for (SceneState.ComponentChange c : e.components) {
                    sb.append(ep).append("C|").append(c.index).append('|').append(c.type).append("=").append(c.kind);
                    for (Map.Entry<String, Object> prop : c.properties.entrySet()) {
                        sb.append(',').append(prop.getKey()).append(':').append(repr(prop.getValue()));
                    }
                    sb.append('\n');
                }
                for (SceneState.ScriptState sc : e.scripts) {
                    sb.append(ep).append("S|").append(sc.index).append("=").append(sc.scriptName)
                      .append(',').append(new java.util.TreeMap<>(sc.fields.asMap()))
                      .append(',').append(new java.util.TreeMap<>(sc.custom.asMap())).append('\n');
                }
            }
        }
        return sb.toString();
    }

    static String repr(Object v) {
        if (v == null) return "null";
        if (v instanceof byte[] b) return "bytes" + java.util.Arrays.toString(b);
        if (v instanceof Map<?, ?> m) return "map" + new java.util.TreeMap<>(m);
        return v.getClass().getSimpleName() + "(" + v + ")";
    }
}
