package xyz.cirno.pseudodcdimming.xposed;

import java.lang.reflect.Method;

/**
 * Wraps {@code DisplayDeviceConfig} to convert a HAL backlight level into nits.
 * Plain reflection instead of the legacy {@code XposedHelpers} API (forbidden for libxposed
 * API 102 modules).
 */
public class DisplayDeviceConfigProxy {
    private final Object obj;
    private final Method getNitsFromBacklightMethod;

    public DisplayDeviceConfigProxy(Object obj) {
        this.obj = obj;
        this.getNitsFromBacklightMethod = findNitsMethod(obj.getClass());
    }

    private static Method findNitsMethod(Class<?> clazz) {
        for (Class<?> c = clazz; c != null; c = c.getSuperclass()) {
            try {
                final Method method = c.getDeclaredMethod("getNitsFromBacklight", float.class);
                method.setAccessible(true);
                return method;
            } catch (NoSuchMethodException ignored) {
            }
        }
        // Fallback: scan by name in case the vendor changed the parameter boxing.
        for (Class<?> c = clazz; c != null; c = c.getSuperclass()) {
            for (Method method : c.getDeclaredMethods()) {
                if ("getNitsFromBacklight".equals(method.getName())
                        && method.getParameterCount() == 1) {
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

    float getNitsFromBacklight(float backlight) {
        if (getNitsFromBacklightMethod == null) {
            return -1;
        }
        try {
            final Object value = getNitsFromBacklightMethod.invoke(obj, backlight);
            if (value != null) {
                return (float) value;
            }
        } catch (Exception e) {
            // ignore
        }
        return -1;
    }
}
