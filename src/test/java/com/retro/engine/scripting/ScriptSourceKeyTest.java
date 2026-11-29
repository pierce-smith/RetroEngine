package com.retro.engine.scripting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.retro.engine.ecs.Entity;
import com.retro.engine.ecs.SceneWorld;
import com.retro.engine.ecs.components.ScriptComponent;
import com.retro.engine.testing.TestEntities;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * A scene resolves its script paths to absolute ones and a prefab keeps "Assets/...". Both spellings of one file must
 * share one compiled class, or a script's static fields split between scene-placed and spawned copies.
 */
class ScriptSourceKeyTest {

    @TempDir Path assets;

    @AfterEach
    void unbindProject() {
        ScriptEngine.setProjectAssetsRoot(null);
    }

    private Path writeScript(String folder, String className, String marker) throws IOException {
        Path file = assets.resolve(folder).resolve(className + ".java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, """
            package com.retro.engine.scripting.user;
            import com.retro.engine.scripting.framework.SimpleEntityScript;
            public class %s extends SimpleEntityScript {
                public static int started;
                public final String marker = "%s";
                public void onStart() { started++; }
            }
            """.formatted(className, marker));
        return file;
    }

    private static Entity withScript(String name, String scriptPath, String scriptName) {
        Entity entity = TestEntities.at(name, 0, 0, 0);
        entity.addComponent(new ScriptComponent(scriptPath, scriptName));
        return entity;
    }

    private static Object instance(Entity entity) {
        Object script = entity.getComponent(ScriptComponent.class).activeScriptInstance;
        assertNotNull(script, entity.name + " has no running script");
        return script;
    }

    @Test
    void sceneAndPrefabSpellingsShareOneClass() throws Exception {
        Path file = writeScript("Scripts", "SharedCounter", "only");
        ScriptEngine.setProjectAssetsRoot(assets.toString());

        SceneWorld world = new SceneWorld();
        Entity placed = withScript("placed", file.toString(), "SharedCounter.java");                // as a scene loads it
        Entity spawned = withScript("spawned", "Assets/Scripts/SharedCounter.java", "SharedCounter.java"); // as a prefab
        world.addEntity(placed, -1);
        world.addEntity(spawned, -1);
        world.play();

        Class<?> type = instance(placed).getClass();
        assertSame(type, instance(spawned).getClass());
        assertEquals(2, type.getField("started").getInt(null));
        world.stop();
    }

    @Test
    void sameNameInDifferentFoldersStaysSeparate() throws Exception {
        writeScript("Enemies", "Brain", "enemy");
        writeScript("Allies", "Brain", "ally");
        ScriptEngine.setProjectAssetsRoot(assets.toString());

        SceneWorld world = new SceneWorld();
        Entity enemy = withScript("enemy", "Assets/Enemies/Brain.java", "Brain.java");
        Entity ally = withScript("ally", assets.resolve("Allies/Brain.java").toString(), "Brain.java");
        world.addEntity(enemy, -1);
        world.addEntity(ally, -1);
        world.play();

        assertNotSame(instance(enemy).getClass(), instance(ally).getClass());
        assertEquals("enemy", instance(enemy).getClass().getField("marker").get(instance(enemy)));
        assertEquals("ally", instance(ally).getClass().getField("marker").get(instance(ally)));
        world.stop();
    }

    @Test
    void sourceKeyUsesOneSpellingPerFile() throws Exception {
        Path file = writeScript("Scripts", "Keyed", "k");
        ScriptEngine.setProjectAssetsRoot(assets.toString());

        assertEquals("Assets/Scripts/Keyed.java", ScriptEngine.sourceKey(file.toString()));
        assertEquals("Assets/Scripts/Keyed.java", ScriptEngine.sourceKey("Assets/Scripts/Keyed.java"));
        assertEquals("Assets/Scripts/Keyed.java", ScriptEngine.sourceKey("Assets\\Scripts\\Keyed.java"));
        // A scene saved on another machine: its absolute path is stale, the part under Assets/ exists here
        assertEquals("Assets/Scripts/Keyed.java", ScriptEngine.sourceKey("D:/Old/Game/Assets/Scripts/Keyed.java"));
        // Outside the project and not in it under Assets/: left as given
        assertEquals("D:/Elsewhere/Tool.java", ScriptEngine.sourceKey("D:\\Elsewhere\\Tool.java"));
    }
}
