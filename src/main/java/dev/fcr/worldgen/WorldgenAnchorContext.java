package dev.fcr.worldgen;

//? if >=26.4 {
import net.minecraft.world.level.levelgen.VerticalAnchor;

public final class WorldgenAnchorContext {
    private final VerticalAnchor.Context context;

    private WorldgenAnchorContext(VerticalAnchor.Context context) {
        this.context = context;
    }

    public static WorldgenAnchorContext create(int minY, int height, int seaLevel) {
        return new WorldgenAnchorContext(new VerticalAnchor.Context(minY, height, seaLevel));
    }

    public int resolveY(VerticalAnchor anchor) {
        return anchor.resolveY(this.context);
    }
}
//?} else {
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.levelgen.VerticalAnchor;
import net.minecraft.world.level.levelgen.WorldGenerationContext;

import java.lang.reflect.Constructor;
import java.lang.reflect.Proxy;

public final class WorldgenAnchorContext {
    private final WorldGenerationContext context;

    private WorldgenAnchorContext(WorldGenerationContext context) {
        this.context = context;
    }

    public static WorldgenAnchorContext create(int minY, int height, int seaLevel) {
        try {
            Constructor<WorldGenerationContext> constructor =
                    WorldGenerationContext.class.getDeclaredConstructor(LevelAccessor.class);
            constructor.setAccessible(true);
            LevelAccessor accessor = (LevelAccessor) Proxy.newProxyInstance(
                    WorldgenAnchorContext.class.getClassLoader(),
                    new Class<?>[] { LevelAccessor.class },
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getMinY" -> minY;
                        case "getHeight" -> height;
                        case "getSeaLevel" -> seaLevel;
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        case "toString" -> "FCRWorldGenerationContext";
                        default -> defaultReturn(method.getReturnType());
                    });
            return new WorldgenAnchorContext(constructor.newInstance(accessor));
        } catch (Throwable ignored) {
            return new WorldgenAnchorContext(null);
        }
    }

    private static Object defaultReturn(Class<?> type) {
        if (type == boolean.class) {
            return false;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == float.class) {
            return 0.0f;
        }
        if (type == double.class) {
            return 0.0;
        }
        if (type == char.class) {
            return (char) 0;
        }
        return null;
    }

    public int resolveY(VerticalAnchor anchor) {
        return anchor.resolveY(this.context);
    }
}
//?}
