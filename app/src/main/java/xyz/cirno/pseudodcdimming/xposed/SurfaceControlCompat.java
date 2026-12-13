package xyz.cirno.pseudodcdimming.xposed;

import android.os.Build;
import android.os.IBinder;
import android.view.SurfaceControl$StaticDisplayInfo;
import android.view.SurfaceControlHidden34;
import android.view.SurfaceControlHiddenUpto33;

/**
 * Resolves a display token to its {@code SurfaceControl.StaticDisplayInfo}.
 *
 * <p>Android 14 moved the public API to {@code SurfaceControl.getStaticDisplayInfo(long)}
 * addressed by physical display id (via {@code DisplayControl}); before that it was addressed
 * by the binder token. Vendor builds may move or rename these helpers, so every lookup is done
 * reflectively with multiple fallbacks instead of a single hard-coded path.</p>
 */
public class SurfaceControlCompat {
    private static final String TAG = "PseudoDcBacklight.SurfaceControl";

    public static SurfaceControl$StaticDisplayInfo getStaticDisplayInfo(IBinder displayToken) {
        if (displayToken == null) {
            return null;
        }
        if (Build.VERSION.SDK_INT >= 34) {
            final DisplayControlProxy dc = DisplayControlProxy.getInstance();
            if (dc != null && dc.hasMethods()) {
                for (long physicalDisplayId : dc.getPhysicalDisplayIds()) {
                    final IBinder token = dc.getPhysicalDisplayToken(physicalDisplayId);
                    if (token != null && token.equals(displayToken)) {
                        final var staticInfo = queryStaticInfoByPhysicalId(physicalDisplayId);
                        if (staticInfo != null) {
                            return staticInfo;
                        }
                    }
                }
            }
            // Fallback: scan SurfaceControl directly.
            return queryStaticInfoReflection(displayToken);
        }
        try {
            return SurfaceControlHiddenUpto33.getStaticDisplayInfo(displayToken);
        } catch (Throwable t) {
            return queryStaticInfoReflection(displayToken);
        }
    }

    private static SurfaceControl$StaticDisplayInfo queryStaticInfoByPhysicalId(long physicalDisplayId) {
        try {
            return SurfaceControlHidden34.getStaticDisplayInfo(physicalDisplayId);
        } catch (Throwable t) {
            log("SurfaceControlHidden34.getStaticDisplayInfo failed", t);
            return null;
        }
    }

    private static SurfaceControl$StaticDisplayInfo queryStaticInfoReflection(IBinder displayToken) {
        try {
            final Class<?> surfaceControl = Class.forName("android.view.SurfaceControl");

            // 1) token-addressed variant (older / some vendor builds)
            try {
                final java.lang.reflect.Method byToken =
                        surfaceControl.getMethod("getStaticDisplayInfo", IBinder.class);
                return (SurfaceControl$StaticDisplayInfo) byToken.invoke(null, displayToken);
            } catch (NoSuchMethodException ignored) {
            }

            // 2) physical-id-addressed variant, walking the id list ourselves
            java.lang.reflect.Method getIds = findMethod(surfaceControl, "getPhysicalDisplayIds");
            java.lang.reflect.Method getToken =
                    findMethod(surfaceControl, "getPhysicalDisplayToken", long.class);
            java.lang.reflect.Method byId =
                    findMethod(surfaceControl, "getStaticDisplayInfo", long.class);
            if (getIds != null && getToken != null && byId != null) {
                final Object idsObj = getIds.invoke(null);
                if (idsObj instanceof long[]) {
                    for (long id : (long[]) idsObj) {
                        final Object token = getToken.invoke(null, id);
                        if (token instanceof IBinder && ((IBinder) token).equals(displayToken)) {
                            return (SurfaceControl$StaticDisplayInfo) byId.invoke(null, id);
                        }
                    }
                }
            }
        } catch (Throwable t) {
            log("reflection static info lookup failed", t);
        }
        return null;
    }

    private static java.lang.reflect.Method findMethod(Class<?> clazz, String name, Class<?>... params) {
        try {
            final java.lang.reflect.Method method = clazz.getMethod(name, params);
            method.setAccessible(true);
            return method;
        } catch (NoSuchMethodException ignored) {
            return null;
        }
    }

    private static void log(String msg, Throwable t) {
        try {
            android.util.Log.w(TAG, msg, t);
        } catch (Throwable ignored) {
        }
    }
}
