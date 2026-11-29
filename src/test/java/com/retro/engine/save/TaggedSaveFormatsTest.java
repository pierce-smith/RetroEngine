package com.retro.engine.save;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The format freeze for save slots: a {@code .rsave} written by every released build must read back exactly as that
 * build read it, and survive a resave. Players keep their saves across game updates, so nothing here may change.
 * Fixtures come from {@code src/test/fixturegen/freeze-formats.sh <tag>} (SaveGen); the list must match
 * {@code TaggedFormatsTest.SAVES}, which checks every fixture on disk is tested.
 */
class TaggedSaveFormatsTest {
    private static final Path TAGGED = Path.of("src/test/resources/formats/tagged");

    @ParameterizedTest
    @ValueSource(strings = { "save-v1-beta5.rsave" })
    void releasedSaveReadsBackExactly(String fixture) throws IOException {
        String expected = Files.readString(TAGGED.resolve(fixture + ".expected"));
        SaveData data = SaveFileFormat.read(Files.readAllBytes(TAGGED.resolve(fixture)));
        assertLines(expected, describe(data));
        assertLines(expected, describe(SaveFileFormat.read(SaveFileFormat.write(data))));
    }

    /** Line by line, so a Windows checkout's CRLF .expected file still compares. */
    private static void assertLines(String expected, String actual) {
        assertEquals(List.of(expected.split("\\R")), List.of(actual.split("\\R")));
    }

    /** Same text as src/test/fixturegen/SaveGen.java#describe. */
    static String describe(SaveData d) {
        StringBuilder sb = new StringBuilder();
        sb.append("V|scene=").append(d.scenePath).append('\n');
        sb.append("V|name=").append(d.displayName).append('\n');
        sb.append("V|savedAt=").append(d.savedAtMillis).append('\n');
        sb.append("V|playTime=").append(d.playTimeSeconds).append('\n');
        sb.append("V|values=").append(new TreeMap<>(d.values.asMap())).append('\n');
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
                      .append(',').append(new TreeMap<>(sc.fields.asMap()))
                      .append(',').append(new TreeMap<>(sc.custom.asMap())).append('\n');
                }
            }
        }
        return sb.toString();
    }

    private static String repr(Object v) {
        if (v == null) return "null";
        if (v instanceof byte[] b) return "bytes" + java.util.Arrays.toString(b);
        if (v instanceof Map<?, ?> m) return "map" + new TreeMap<>(m);
        return v.getClass().getSimpleName() + "(" + v + ")";
    }
}
