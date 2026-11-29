package com.retro.engine.graphics;

import com.retro.engine.api.Internal;
import com.retro.engine.core.Log;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * One warning per process for a fixed per-frame render cap. The same scene goes over the limit every frame, so it
 * is logged once; otherwise the extra characters, particles or lights simply vanish with nothing in the log.
 */
@Internal
public final class RenderLimits {
    private static final Set<String> WARNED = ConcurrentHashMap.newKeySet();

    private RenderLimits() {}

    public static void warnOverCapacity(String what, int limit, String consequence) {
        if (!WARNED.add(what)) return;
        Log.warn("RenderLimits", "More than " + limit + " " + what + " in one frame. " + consequence);
    }
}
