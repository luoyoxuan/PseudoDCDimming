package xyz.cirno.pseudodcdimming.xposed;

import java.lang.reflect.Method;

/**
 * Wraps {@code com.android.server.display.color.DisplayTransformManager} and applies a
 * per-channel gain through its color matrix API.
 *
 * <p>Method lookup is name/type based instead of exact-signature based so vendor builds that
 * gained extra parameters (or changed visibility) still resolve.</p>
 */
public class DisplayTransformManagerProxy {
    private final Object obj;
    private final Method setColorMatrixMethod;
    private final Method needsLinearColorMatrixMethod;

    public DisplayTransformManagerProxy(Object obj) {
        this.obj = obj;
        this.setColorMatrixMethod = findSetColorMatrix(obj.getClass());
        this.needsLinearColorMatrixMethod = findMethod(obj.getClass(), "needsLinearColorMatrix");
    }

    private static Method findSetColorMatrix(Class<?> clazz) {
        for (Class<?> c = clazz; c != null; c = c.getSuperclass()) {
            for (Method method : c.getDeclaredMethods()) {
                if (!"setColorMatrix".equals(method.getName())) continue;
                final Class<?>[] params = method.getParameterTypes();
                if (params.length >= 2 && params[0] == int.class && params[1] == float[].class) {
                    try {
                        method.setAccessible(true);
                        return method;
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        return null;
    }

    private static Method findMethod(Class<?> clazz, String name) {
        for (Class<?> c = clazz; c != null; c = c.getSuperclass()) {
            try {
                final Method method = c.getDeclaredMethod(name);
                method.setAccessible(true);
                return method;
            } catch (NoSuchMethodException ignored) {
            }
        }
        return null;
    }

    public void setColorMatrix(int level, float[] value) {
        if (setColorMatrixMethod == null) return;
        try {
            final int paramCount = setColorMatrixMethod.getParameterCount();
            final Object[] args = new Object[paramCount];
            args[0] = level;
            args[1] = value;
            for (int i = 2; i < paramCount; i++) {
                args[i] = defaultValue(setColorMatrixMethod.getParameterTypes()[i]);
            }
            setColorMatrixMethod.invoke(obj, args);
        } catch (Exception ignored) {
        }
    }

    public boolean needsLinearColorMatrix() {
        if (needsLinearColorMatrixMethod == null) return true;
        try {
            return (boolean) needsLinearColorMatrixMethod.invoke(obj);
        } catch (Exception e) {
            return false;
        }
    }

    private static Object defaultValue(Class<?> type) {
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0f;
        if (type == double.class) return 0d;
        return null;
    }
}
