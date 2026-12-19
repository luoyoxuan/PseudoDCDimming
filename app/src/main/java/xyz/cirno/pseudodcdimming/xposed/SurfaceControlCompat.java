package xyz.cirno.pseudodcdimming.xposed;

import android.os.Build;
import android.os.IBinder;

import java.lang.reflect.Method;

/**
 * 通过反射调用平台隐藏 API {@code android.view.SurfaceControl.getStaticDisplayInfo(...)}。
 *
 * 不能依赖 hidden-api 里的 {@code SurfaceControlHidden34} 等 stub 类：
 * 它们是 compileOnly、不会打进 APK；上游靠 RefineAs 插件在编译期把调用改写成真正的
 * SurfaceControl 调用，我们去掉该插件后就必须自己反射调用。
 */
public class SurfaceControlCompat {

    private static volatile ClassLoader sClassLoader;

    private static volatile Method sGetStaticDisplayInfoById;    // (long) -> StaticDisplayInfo
    private static volatile Method sGetStaticDisplayInfoByToken; // (IBinder) -> StaticDisplayInfo
    private static volatile boolean sResolved;

    public static void setClassLoader(ClassLoader cl) {
        sClassLoader = cl;
        sResolved = false;
    }

    private static void ensureMethods(ClassLoader cl) {
        if (sResolved) return;
        try {
            Class<?> sc = Class.forName("android.view.SurfaceControl", false, cl);
            for (Method m : sc.getDeclaredMethods()) {
                if (!"getStaticDisplayInfo".equals(m.getName())) continue;
                final Class<?>[] p = m.getParameterTypes();
                if (p.length != 1) continue;
                if (p[0] == long.class) {
                    m.setAccessible(true);
                    sGetStaticDisplayInfoById = m;
                } else if (p[0] == IBinder.class) {
                    m.setAccessible(true);
                    sGetStaticDisplayInfoByToken = m;
                }
            }
        } catch (Throwable ignored) {
        }
        sResolved = true;
    }

    /** 返回平台 StaticDisplayInfo 对象，取不到时返回 null。 */
    public static Object getStaticDisplayInfo(IBinder displayToken) {
        ClassLoader cl = sClassLoader;
        if (cl == null) cl = Thread.currentThread().getContextClassLoader();
        if (cl == null) cl = SurfaceControlCompat.class.getClassLoader();
        ensureMethods(cl);

        final Method byId = sGetStaticDisplayInfoById;
        final Method byToken = sGetStaticDisplayInfoByToken;

        if (Build.VERSION.SDK_INT >= 34 && byId != null) {
            var dc = DisplayControlProxy.getInstance();
            if (dc != null) {
                for (var physicalDisplayId : dc.getPhysicalDisplayIds()) {
                    if (displayToken.equals(dc.getPhysicalDisplayToken(physicalDisplayId))) {
                        try {
                            Object info = byId.invoke(null, physicalDisplayId);
                            if (info != null) return info;
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        }
        if (byToken != null) {
            try {
                Object info = byToken.invoke(null, displayToken);
                if (info != null) return info;
            } catch (Throwable ignored) {
            }
        }
        if (byId != null) {
            var dc = DisplayControlProxy.getInstance();
            if (dc != null) {
                for (var physicalDisplayId : dc.getPhysicalDisplayIds()) {
                    if (displayToken.equals(dc.getPhysicalDisplayToken(physicalDisplayId))) {
                        try {
                            return byId.invoke(null, physicalDisplayId);
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        }
        return null;
    }

    /** 读取 StaticDisplayInfo.isInternal（public 字段优先，其次 declared 字段）。 */
    public static boolean isInternal(Object staticDisplayInfo) {
        if (staticDisplayInfo == null) return false;
        try {
            var f = staticDisplayInfo.getClass().getField("isInternal");
            f.setAccessible(true);
            return f.getBoolean(staticDisplayInfo);
        } catch (Throwable ignored) {
        }
        try {
            var f = staticDisplayInfo.getClass().getDeclaredField("isInternal");
            f.setAccessible(true);
            return f.getBoolean(staticDisplayInfo);
        } catch (Throwable ignored) {
            return false;
        }
    }
}
