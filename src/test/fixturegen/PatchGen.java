package com.retro.engine.modding;

import com.retro.engine.ecs.Component;
import com.retro.engine.ecs.Entity;
import com.retro.engine.ecs.SceneSettings;
import com.retro.engine.ecs.components.BoxCollider;
import com.retro.engine.ecs.components.Light;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The {@code .rpatch} fixture, for tags from beta5 on: the Creation Kit writer's diff of a small scene, with every
 * operation kind. The {@code .expected} file is the baseline after that same build applied the patch.
 *
 * args: outDir tagName
 */
public class PatchGen {
    static final String TARGET = "Assets/Scenes/Main.rscene";

    public static void main(String[] args) throws Exception {
        Path out = Path.of(args[0]);
        String tag = args[1];
        Path work = Files.createTempDirectory("patchgen");
        Path modRoot = Files.createDirectories(work.resolve("fixture_mod"));
        Files.writeString(modRoot.resolve(ModManifest.FILE_NAME),
                "{ \"id\": \"fixture_mod\", \"name\": \"Fixture Mod\", \"version\": \"1.0.0\" }", StandardCharsets.UTF_8);
        ModManifest mod = ModManifest.read(modRoot.toFile());
        ModVirtualFileSystem vfs = ModVirtualFileSystem.empty(Files.createDirectories(work.resolve("Assets")).toFile());

        List<Entity> current = baseline();
        Entity sun = find(current, "sun"), crate = find(current, "crate");
        sun.removeComponent(Light.class);
        BoxCollider sunBox = new BoxCollider();
        sunBox.isTrigger = true;
        sun.addComponent(sunBox);
        crate.name = "Big Crate";
        crate.getTransform().posY = 2.5f;
        crate.getComponent(BoxCollider.class).sizeX = 3.25f;
        current.remove(find(current, "lid"));
        crate.removeChildId("lid");
        Entity barrel = new Entity("barrel", "Barrel", null);
        barrel.getTransform().posX = -4;
        BoxCollider barrelBox = new BoxCollider();
        barrelBox.collidesWith = "Default,Player";
        barrel.addComponent(barrelBox);
        current.add(barrel);
        SceneSettings before = new SceneSettings(), after = new SceneSettings();
        after.rememberWhenLeft = !before.rememberWhenLeft;

        Map<String, Object> doc = new SceneDeltaWriter(mod, vfs).diff(TARGET, baseline(), current, before, after);
        Path file = out.resolve("rpatch-" + tag + ".rpatch");
        Files.writeString(file, MiniJson.write(doc), StandardCharsets.UTF_8);

        SceneDeltaPatcher.Patch patch = SceneDeltaPatcher.parse(file.toFile(), "fixture_mod");
        List<Entity> patched = baseline();
        SceneSettings settings = new SceneSettings();
        SceneDeltaPatcher.Result r = new SceneDeltaPatcher(vfs).apply(patch, patched, settings);
        if (r.failed() != 0) throw new IllegalStateException(r.failed() + " operations failed");
        Files.writeString(Path.of(file + ".expected"), "R|applied=" + r.applied() + "\n" + describe(patched, settings));
        System.out.println(tag + ": rpatch written");
    }

    /** Same scene as TaggedFormatsTest.patchBaseline. */
    static List<Entity> baseline() {
        Entity sun = new Entity("sun", "Sun", null);
        Light light = new Light();
        light.intensity = 1.5f;
        sun.addComponent(light);
        Entity crate = new Entity("crate", "Crate", null);
        crate.addComponent(new BoxCollider());
        Entity lid = new Entity("lid", "Lid", null);
        lid.parentId = crate.id;
        crate.addChildId(lid.id);
        return new ArrayList<>(List.of(sun, crate, lid));
    }

    static Entity find(List<Entity> es, String id) {
        return es.stream().filter(e -> id.equals(e.id)).findFirst().orElseThrow();
    }

    /** Same text as TaggedFormatsTest.describePatched. */
    static String describe(List<Entity> es, SceneSettings settings) {
        StringBuilder sb = new StringBuilder();
        sb.append("S|rememberWhenLeft=").append(settings.rememberWhenLeft).append('\n');
        List<Entity> sorted = new ArrayList<>(es);
        sorted.sort((a, b) -> a.id.compareTo(b.id));
        for (Entity e : sorted) {
            var t = e.getTransform();
            sb.append("X|").append(e.id).append("=").append(e.name).append(',').append(e.parentId)
              .append(",pos=").append(t.posX).append(',').append(t.posY).append(',').append(t.posZ).append('\n');
            for (Component c : e.getAllComponents()) {
                if (c == t) continue;
                sb.append("C|").append(e.id).append('|').append(c.getClass().getSimpleName());
                if (c instanceof Light l) sb.append("=intensity:").append(l.intensity);
                if (c instanceof BoxCollider b) sb.append("=size:").append(b.sizeX).append(",trigger:").append(b.isTrigger).append(",with:").append(b.collidesWith);
                sb.append('\n');
            }
        }
        return sb.toString();
    }
}
