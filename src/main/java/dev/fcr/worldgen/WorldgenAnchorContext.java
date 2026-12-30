package dev.fcr.worldgen;

import net.minecraft.world.level.levelgen.VerticalAnchor;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

public final class WorldgenAnchorContext {
    private final Object context;

    private WorldgenAnchorContext(Object context) {
        this.context = context;
    }

    public static WorldgenAnchorContext create(int minY, int height, int seaLevel) {
        try {
            Class<?> contextType = Class.forName("net.minecraft.world.level.levelgen.VerticalAnchor$Context");
            Constructor<?> anchorConstructor = contextType.getConstructor(int.class, int.class, int.class);
            return new WorldgenAnchorContext(anchorConstructor.newInstance(minY, height, seaLevel));
        } catch (Throwable ignored) {
            try {
                Class<?> generationContextType = Class.forName("net.minecraft.world.level.levelgen.WorldGenerationContext");
                Class<?> levelAccessorType = Class.forName("net.minecraft.world.level.LevelAccessor");
                Constructor<?> constructor = generationContextType.getDeclaredConstructor(levelAccessorType);
                constructor.setAccessible(true);
                Object accessor = Proxy.newProxyInstance(
                        WorldgenAnchorContext.class.getClassLoader(),
                        new Class<?>[] { levelAccessorType },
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
            } catch (Throwable alsoIgnored) {
                return new WorldgenAnchorContext(null);
            }
        }
    }

    public int resolveY(VerticalAnchor anchor) {
        try {
            Method resolve = anchor.getClass().getMethod("resolveY", context.getClass());
            return (Integer) resolve.invoke(anchor, context);
        } catch (Throwable ignored) {
            return 0;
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
}
