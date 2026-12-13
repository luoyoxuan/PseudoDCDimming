package xyz.cirno.pseudodcdimming.xposed;

import android.annotation.SuppressLint;
import android.os.IBinder;

import java.lang.reflect.Method;

/**
 * Access to the system-server {@code DisplayControl} helper that maps physical display ids
 * to binder tokens (Android 14+).
 *
 * <p>Looked up reflectively rather than through a fixed signature so vendor builds that
 * rename or extend {@code DisplayControl} still resolve. When the helper is unavailable the
 * caller falls back to {@link SurfaceControlCompat}'s own reflection path.</p>
 */
@SuppressLint("PrivateApi")
public class DisplayControlProxy {
    private static DisplayControlProxy instance;
    private Method getPhysicalDisplayIdsMethod;
    private Method getPhysicalDisplayTokenMethod;

    public static void initialize(ClassLoader systemServerClassLoader) {
        if (instance == null) {
            instance = new DisplayControlProxy(systemServerClassLoader);
        }
    }

    public static DisplayControlProxy getInstance() {
        return instance;
    }

    private DisplayControlProxy(ClassLoader systemServerClassLoader) {
        try {
            final Class<?> clazz = systemServerClassLoader.loadClass("com.android.server.display.DisplayControl");

            for (Method method : clazz.getDeclaredMethods()) {
                if ("getPhysicalDisplayIds".equals(method.getName())
                        && method.getParameterCount() == 0
                        && long[].class.isAssignableFrom(method.getReturnType())) {
                    getPhysicalDisplayIdsMethod = method;
                    break;
                }
            }
            for (Method method : clazz.getDeclaredMethods()) {
                if ("getPhysicalDisplayToken".equals(method.getName())
                        && method.getParameterCount() == 1
                        && method.getParameterTypes()[0] == long.class
                        && IBinder.class.isAssignableFrom(method.getReturnType())) {
                    getPhysicalDisplayTokenMethod = method;
                    break;
                }
            }
            if (getPhysicalDisplayIdsMethod != null) {
                getPhysicalDisplayIdsMethod.setAccessible(true);
            }
            if (getPhysicalDisplayTokenMethod != null) {
                getPhysicalDisplayTokenMethod.setAccessible(true);
            }
        } catch (Exception e) {
            // ignored: fallbacks will be used
        }
    }

    public boolean hasMethods() {
        return getPhysicalDisplayIdsMethod != null && getPhysicalDisplayTokenMethod != null;
    }

    public long[] getPhysicalDisplayIds() {
        if (getPhysicalDisplayIdsMethod == null) return new long[0];
        try {
            return (long[]) getPhysicalDisplayIdsMethod.invoke(null);
        } catch (Exception e) {
            return new long[0];
        }
    }

    public IBinder getPhysicalDisplayToken(long physicalDisplayId) {
        if (getPhysicalDisplayTokenMethod == null) return null;
        try {
            return (IBinder) getPhysicalDisplayTokenMethod.invoke(null, physicalDisplayId);
        } catch (Exception e) {
            return null;
        }
    }
}
