package com.retro.engine.navigation;

import static com.retro.engine.ecs.components.RigidBodyComponent.MotionType.STATIC;
import static com.retro.engine.testing.TestEntities.at;
import static com.retro.engine.testing.TestEntities.box;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.retro.engine.ecs.Entity;
import com.retro.engine.ecs.components.NavMeshAgent;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

/** Many agents repathing on the same frame are planned over several frames, and none of them starves. */
class NavMeshPlanBudgetTest {

    private static final float DT = 1.0f / 60.0f;

    private static NavMeshSystem system() {
        List<Entity> floor = new ArrayList<>();
        floor.add(box(0, -0.5f, 0, 40, 1, 40, STATIC));
        NavMeshBaker.Result result = NavMeshBaker.bake(floor, null, new NavMeshBaker.Settings());
        assertNotNull(result.mesh(), result.message());
        NavMeshSystem system = new NavMeshSystem();
        system.setMesh(result.mesh());
        return system;
    }

    private static List<Entity> agents(int n) {
        List<Entity> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            Entity e = at("agent" + i, -15 + (i % 10) * 3, 0, -15 + (i / 10) * 3);
            e.addComponent(new NavMeshAgent());
            out.add(e);
        }
        return out;
    }

    private static int pending(List<Entity> agents) {
        int n = 0;
        for (Entity e : agents) if (e.getComponent(NavMeshAgent.class).pathPending) n++;
        return n;
    }

    @Test
    void aCrowdRequestingAtOnceIsPlannedAFewPerFrameAndEveryoneGetsAPath() {
        NavMeshSystem system = system();
        List<Entity> crowd = agents(50);
        for (Entity e : crowd) e.getComponent(NavMeshAgent.class).setDestination(15, 0, 15);

        system.update(DT, crowd);
        assertEquals(50 - NavMeshSystem.MAX_PLANS_PER_UPDATE, pending(crowd), "only the budget is planned on the first frame");

        int frames = 1;
        while (pending(crowd) > 0 && frames < 100) {
            system.update(DT, crowd);
            frames++;
        }
        assertEquals((50 + NavMeshSystem.MAX_PLANS_PER_UPDATE - 1) / NavMeshSystem.MAX_PLANS_PER_UPDATE, frames);
        for (Entity e : crowd) assertTrue(e.getComponent(NavMeshAgent.class).hasPath, e.name + " got no path");
    }

    /** Agents that re-request every frame (chasing a moving target) must not starve the ones after them. */
    @Test
    void agentsThatAskEveryFrameDoNotStarveTheRest() {
        NavMeshSystem system = system();
        List<Entity> crowd = agents(30);
        for (Entity e : crowd) e.getComponent(NavMeshAgent.class).setDestination(15, 0, 15);
        int[] planned = new int[crowd.size()];
        for (int frame = 0; frame < 20; frame++) {
            // The first ten chase: they ask again every frame
            for (int i = 0; i < 10; i++) crowd.get(i).getComponent(NavMeshAgent.class).setDestination(15, 0, 15 - frame * 0.01f);
            boolean[] before = new boolean[crowd.size()];
            for (int i = 0; i < crowd.size(); i++) before[i] = crowd.get(i).getComponent(NavMeshAgent.class).pathPending;
            system.update(DT, crowd);
            for (int i = 0; i < crowd.size(); i++) {
                if (before[i] && !crowd.get(i).getComponent(NavMeshAgent.class).pathPending) planned[i]++;
            }
        }
        for (int i = 10; i < crowd.size(); i++) assertTrue(planned[i] >= 1, "agent " + i + " never planned");
        for (int i = 0; i < 10; i++) assertTrue(planned[i] >= 2, "chaser " + i + " planned only " + planned[i] + " times");
    }
}
