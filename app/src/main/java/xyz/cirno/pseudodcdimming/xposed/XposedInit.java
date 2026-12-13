package xyz.cirno.pseudodcdimming.xposed;

import android.content.pm.IPackageManager;
import android.os.Binder;
import android.os.Build;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Parcelable;
import android.os.ServiceManager;
import android.util.Log;

import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import xyz.cirno.pseudodcdimming.BacklightRequest;
import xyz.cirno.pseudodcdimming.BuildConfig;
import xyz.cirno.pseudodcdimming.IBacklightOverrideService;
import xyz.cirno.pseudodcdimming.ServiceDiscovery;
import xyz.cirno.pseudodcdimming.ServiceDiscoveryResult;

/**
 * Pseudo DC Dimming — libxposed API 102 entry point.
 *
 * <p>Migrated from the legacy {@code de.robv.android.xposed} API to
 * {@code io.github.libxposed.api} 102. API 102 modules are forbidden from touching the
 * legacy XposedBridge/XposedHelpers API, so every reflective helper used here is plain
 * {@code java.lang.reflect}.</p>
 *
 * <p><b>Non-AOSP / HyperOS compatibility:</b> vendor systems (Xiaomi HyperOS and friends)
 * keep adding vendor-only overloads to
 * {@code LocalDisplayAdapter$BacklightAdapter#setBacklight}. Instead of hard-coding one
 * signature, we discover and hook <b>every</b> declared overload whose first four parameters
 * are floats, passing any remaining vendor parameters through untouched. The same adaptive
 * strategy is used for the display-device / backlight-adapter hooks, so a refactored or
 * extended framework class still gets picked up instead of failing outright.</p>
 */
public class XposedInit extends XposedModule {
    private static final String TAG = "PseudoDcBacklight.Xposed";
    private static final String MI_OS_VERSION_PROP = "ro.mi.os.version.name";

    /**
     * Guards against vendor overloads that delegate to each other (e.g. a HyperOS
     * {@code setBacklight(..., boolean)} that internally calls the AOSP
     * {@code setBacklight(float,float,float,float)}). Without this, both hooks would run and
     * the gain would be applied twice / cancelled out.
     */
    private static final ThreadLocal<Boolean> IN_SET_BACKLIGHT = new ThreadLocal<>();

    /** BacklightAdapter instance -> whether it belongs to the internal panel. */
    private final Map<Object, Boolean> internalBacklightAdapters =
            Collections.synchronizedMap(new WeakHashMap<>());

    private final List<XposedInterface.HookHandle> installedHooks = new ArrayList<>();

    private BacklightOverrideService overrideService;
    private boolean initialized = false;

    @Override
    public void onSystemServerStarting(SystemServerStartingParam param) {
        final ClassLoader classLoader = param.getClassLoader();
        try {
            log(Log.INFO, TAG, "system_server starting (framework=" + getFrameworkName()
                    + " " + getFrameworkVersion() + ", api=" + getApiVersion()
                    + ", sdk=" + Build.VERSION.SDK_INT
                    + ", " + MI_OS_VERSION_PROP + "=" + readSystemProperty(MI_OS_VERSION_PROP) + ")");
            initialize(classLoader);
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "failed to initialize Pseudo DC Dimming", t);
        }
    }

    private void initialize(ClassLoader classLoader) throws Throwable {
        if (initialized) return;
        initialized = true;

        if (Build.VERSION.SDK_INT >= 34) {
            DisplayControlProxy.initialize(classLoader);
        }

        overrideService = new BacklightOverrideService(this, classLoader);

        final Class<?> localDisplayDeviceClass = Class.forName(
                "com.android.server.display.LocalDisplayAdapter$LocalDisplayDevice",
                false, classLoader);
        final Class<?> backlightAdapterClass = Class.forName(
                "com.android.server.display.LocalDisplayAdapter$BacklightAdapter",
                false, classLoader);

        final List<Method> setBacklightMethods = collectSetBacklightMethods(backlightAdapterClass);
        if (setBacklightMethods.isEmpty()) {
            throw new NoSuchMethodException(
                    "No BacklightAdapter.setBacklight(float,float,float,float...) overload found");
        }
        final Method refreshMethod = pickRefreshMethod(setBacklightMethods);

        hookDisplayDeviceConfig(localDisplayDeviceClass);
        hookBacklightAdapterConstructors(backlightAdapterClass, refreshMethod);
        for (Method method : setBacklightMethods) {
            hookSetBacklightMethod(method);
        }
        try {
            hookServiceDiscovery(classLoader);
        } catch (Throwable t) {
            // The binder discovery hook is optional; dimming still works if the class is
            // renamed or restructured by the vendor.
            log(Log.WARN, TAG, "service discovery hook unavailable; settings UI may not connect", t);
        }

        log(Log.INFO, TAG, "initialized: " + setBacklightMethods.size()
                + " setBacklight overload(s) hooked, refresh target=" + refreshMethod);
    }

    // ------------------------------------------------------------------------------------
    // Hook installation helpers
    // ------------------------------------------------------------------------------------

    private void installHook(Executable executable, XposedInterface.Hooker hooker) {
        installedHooks.add(hook(executable)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept(hooker));
    }

    /**
     * Finds every {@code setBacklight(...)} overload whose first four parameters are floats.
     * This covers AOSP's {@code (float,float,float,float)}, HyperOS'
     * {@code (float,float,float,float,boolean galleryHdrBoost)} and any future variant.
     */
    private static List<Method> collectSetBacklightMethods(Class<?> backlightAdapterClass) {
        final List<Method> result = new ArrayList<>();
        for (Class<?> clazz = backlightAdapterClass; clazz != null; clazz = clazz.getSuperclass()) {
            for (Method method : clazz.getDeclaredMethods()) {
                if (!"setBacklight".equals(method.getName())) continue;
                final Class<?>[] params = method.getParameterTypes();
                if (params.length < 4) continue;
                if (params[0] != float.class || params[1] != float.class
                        || params[2] != float.class || params[3] != float.class) {
                    continue;
                }
                try {
                    method.setAccessible(true);
                } catch (Throwable ignored) {
                }
                result.add(method);
            }
            if (result.size() > 16) break;
        }
        return result;
    }

    /** Prefers the plain 4-float overload for refreshing brightness after a preference change. */
    private static Method pickRefreshMethod(List<Method> methods) {
        for (Method method : methods) {
            if (method.getParameterCount() == 4) return method;
        }
        return methods.get(0);
    }

    /**
     * Hooks the display-device hooks that give us the {@code DisplayDeviceConfig} (needed to
     * map HAL backlight levels to nits). Works through the constructor that receives
     * {@code SurfaceControl.StaticDisplayInfo}; if no such constructor exists, falls back to
     * hooking {@code getDisplayDeviceConfig()} and inspecting the device's static info.
     */
    private void hookDisplayDeviceConfig(Class<?> localDisplayDeviceClass) {
        boolean hookedConstructor = false;
        for (Constructor<?> constructor : localDisplayDeviceClass.getDeclaredConstructors()) {
            final Class<?>[] params = constructor.getParameterTypes();
            int staticInfoIndex = -1;
            int firstDisplayIndex = -1;
            for (int i = 0; i < params.length; i++) {
                final String name = params[i].getName();
                if (staticInfoIndex < 0 && name.endsWith("$StaticDisplayInfo")) {
                    staticInfoIndex = i;
                }
                if (params[i] == boolean.class) {
                    firstDisplayIndex = i;
                }
            }
            if (staticInfoIndex < 0) continue;

            final int staticInfoArg = staticInfoIndex;
            final int firstDisplayArg = firstDisplayIndex;
            installHook(constructor, chain -> {
                final Object result = chain.proceed();
                final Object staticInfo = chain.getArg(staticInfoArg);
                final boolean fallback = firstDisplayArg >= 0
                        && Boolean.TRUE.equals(chain.getArg(firstDisplayArg));
                if (!isInternalDisplay(staticInfo, fallback)) {
                    return result;
                }
                try {
                    final Object device = chain.getThisObject();
                    final Object config = invokeNoArg(device, "getDisplayDeviceConfig");
                    if (config != null) {
                        overrideService.lateInitialize(new DisplayDeviceConfigProxy(config));
                    }
                } catch (Throwable t) {
                    log(Log.ERROR, TAG, "failed to obtain DisplayDeviceConfig", t);
                }
                return result;
            });
            hookedConstructor = true;
            log(Log.INFO, TAG, "hooked LocalDisplayDevice constructor " + constructor);
        }

        if (hookedConstructor) return;

        // Fallback: hook getDisplayDeviceConfig() directly and decide by the device's own
        // static info / display info.
        for (Method method : localDisplayDeviceClass.getDeclaredMethods()) {
            if (!"getDisplayDeviceConfig".equals(method.getName())) continue;
            final int paramCount = method.getParameterCount();
            installHook(method, chain -> {
                final Object result = chain.proceed();
                final Object device = chain.getThisObject();
                if (!isInternalDevice(device)) return result;
                if (result != null) {
                    overrideService.lateInitialize(new DisplayDeviceConfigProxy(result));
                }
                return result;
            });
            log(Log.INFO, TAG, "fallback: hooked getDisplayDeviceConfig with "
                    + paramCount + " parameter(s)");
            return;
        }
    }

    private void hookBacklightAdapterConstructors(Class<?> backlightAdapterClass, Method refreshMethod) {
        int hooked = 0;
        for (Constructor<?> constructor : backlightAdapterClass.getDeclaredConstructors()) {
            final Class<?>[] params = constructor.getParameterTypes();
            final int tokenArg = firstIndexOf(params, IBinder.class);
            if (tokenArg < 0) continue;

            installHook(constructor, chain -> {
                final Object result = chain.proceed();
                final Object adapter = chain.getThisObject();
                Boolean internal = resolveAdapterInternal(adapter, chain.getArgs(), params);
                if (internal == null) internal = Boolean.FALSE;

                internalBacklightAdapters.put(adapter, internal);
                if (internal) {
                    overrideService.backlightAdapter = new BacklightAdapterProxy(adapter, refreshMethod);
                    log(Log.INFO, TAG, "attached internal backlight adapter");
                }
                return result;
            });
            hooked++;
            log(Log.INFO, TAG, "hooked BacklightAdapter constructor " + constructor);
        }

        if (hooked == 0) {
            log(Log.WARN, TAG, "no IBinder-leading BacklightAdapter constructor found; "
                    + "falling back to on-demand internal detection in setBacklight hooks");
        }
    }

    private void hookSetBacklightMethod(Method method) {
        try {
            final boolean deoptimized = deoptimize(method);
            log(Log.INFO, TAG, "deoptimize(" + method.getName() + "): " + deoptimized);
        } catch (Throwable t) {
            log(Log.WARN, TAG, "deoptimize failed for " + method, t);
        }
        installHook(method, new SetBacklightHooker());
        log(Log.INFO, TAG, "hooked " + method);
    }

    private void hookServiceDiscovery(ClassLoader classLoader) throws Throwable {
        final Class<?> binderServiceClass = Class.forName(
                "com.android.server.display.DisplayManagerService$BinderService",
                false, classLoader);
        final Method onTransact = Class.forName(
                        "android.hardware.display.IDisplayManager$Stub", false, classLoader)
                .getDeclaredMethod("onTransact", int.class, Parcel.class, Parcel.class, int.class);
        onTransact.setAccessible(true);

        installHook(onTransact, chain -> {
            final Object thisObject = chain.getThisObject();
            if (thisObject == null || !thisObject.getClass().equals(binderServiceClass)) {
                return chain.proceed();
            }
            final int code = (Integer) chain.getArg(0);
            if (code != ServiceDiscovery.TRANSACTION_SERVICE_DISCOVERY) {
                return chain.proceed();
            }
            final Parcel reply = (Parcel) chain.getArg(2);

            final IBinder packageManagerBinder = ServiceManager.getService("package");
            if (packageManagerBinder == null) {
                return chain.proceed();
            }
            final int uid = Binder.getCallingUid();
            final IPackageManager pm = IPackageManager.Stub.asInterface(packageManagerBinder);
            final String callingPackage = pm.getNameForUid(uid);
            if (!BuildConfig.APPLICATION_ID.equals(callingPackage)) {
                return chain.proceed();
            }
            if (reply == null) {
                return false;
            }
            final ServiceDiscoveryResult response = new ServiceDiscoveryResult();
            response.version = IBacklightOverrideService.VERSION;
            response.service = overrideService.binderService.asBinder();
            response.writeToParcel(reply, Parcelable.PARCELABLE_WRITE_RETURN_VALUE);
            return true;
        });
        log(Log.INFO, TAG, "hooked IDisplayManager.Stub#onTransact for service discovery");
    }

    // ------------------------------------------------------------------------------------
    // setBacklight interceptor
    // ------------------------------------------------------------------------------------

    private final class SetBacklightHooker implements XposedInterface.Hooker {
        @Override
        public Object intercept(XposedInterface.Chain chain) throws Throwable {
            // Vendor overload delegation: only the outermost call does the work.
            if (Boolean.TRUE.equals(IN_SET_BACKLIGHT.get())) {
                return chain.proceed();
            }

            final Object adapter = chain.getThisObject();
            Boolean isInternal = internalBacklightAdapters.get(adapter);
            if (isInternal == null) {
                // No constructor hook (or a brand-new adapter instance): detect on demand.
                isInternal = resolveAdapterInternal(adapter, chain.getArgs(), null);
                if (isInternal != null) {
                    internalBacklightAdapters.put(adapter, isInternal);
                    if (isInternal) {
                        final List<Method> adapterMethods = collectSetBacklightMethods(adapter.getClass());
                        if (!adapterMethods.isEmpty()) {
                            overrideService.backlightAdapter = new BacklightAdapterProxy(
                                    adapter, pickRefreshMethod(adapterMethods));
                        }
                    }
                }
            }
            if (isInternal == null || !isInternal) {
                return chain.proceed();
            }

            IN_SET_BACKLIGHT.set(Boolean.TRUE);
            try {
                final float requestSdrBacklight = (Float) chain.getArg(0);
                final float requestSdrNits = (Float) chain.getArg(1);
                final float requestBacklight = (Float) chain.getArg(2);
                final float requestNits = (Float) chain.getArg(3);
                final BacklightRequest request =
                        new BacklightRequest(requestSdrBacklight, requestSdrNits, requestBacklight, requestNits);

                final BacklightOverrideState previous = overrideService.getLastBacklightOverrideState();
                final BacklightOverrideState overrideState = overrideService.getOverrideBacklightAndGain(request);
                final BacklightRequest override = overrideState.overrideRequest;

                final Object[] args = chain.getArgs().toArray();
                args[0] = override.sdrBacklightLevel;
                args[1] = override.sdrBacklightNits;
                args[2] = override.backlightLevel;
                args[3] = override.backlightNits;
                // Vendor parameters beyond the first four (e.g. HyperOS' galleryHdrBoost) are
                // intentionally passed through unchanged.

                log(Log.DEBUG, TAG, String.format(Locale.ROOT,
                        "setBacklight(%f->%f, %f->%f, %f->%f, %f->%f)",
                        requestSdrBacklight, override.sdrBacklightLevel,
                        requestSdrNits, override.sdrBacklightNits,
                        requestBacklight, override.backlightLevel,
                        requestNits, override.backlightNits));

                final boolean gainAfterBrightness =
                        override.backlightLevel <= previous.overrideRequest.backlightLevel;
                if (!gainAfterBrightness) {
                    // Hardware brightness goes up: darken first, then brighten the panel.
                    overrideService.setTransformGain(overrideState.gain);
                }
                try {
                    return chain.proceed(args);
                } finally {
                    if (gainAfterBrightness) {
                        // Hardware brightness goes down: dim first, then raise the gain.
                        overrideService.setTransformGain(overrideState.gain);
                    }
                    overrideService.notifyAllListeners();
                }
            } finally {
                IN_SET_BACKLIGHT.remove();
            }
        }
    }

    // ------------------------------------------------------------------------------------
    // Reflection helpers
    // ------------------------------------------------------------------------------------

    private static int firstIndexOf(Class<?>[] params, Class<?> type) {
        for (int i = 0; i < params.length; i++) {
            if (type.isAssignableFrom(params[i])) return i;
        }
        return -1;
    }

    /**
     * Determines whether a {@code BacklightAdapter} belongs to the internal panel, tolerating
     * vendor refactors. Tries, in order: a token in the constructor arguments (via
     * {@code SurfaceControl.StaticDisplayInfo}), any {@code mDisplayToken}-like field, then an
     * {@code mIsInternal}-like boolean field.
     */
    private Boolean resolveAdapterInternal(Object adapter, List<Object> args, Class<?>[] paramTypes) {
        if (adapter == null) return null;
        for (Object arg : args) {
            if (arg instanceof IBinder) {
                try {
                    final var staticInfo = SurfaceControlCompat.getStaticDisplayInfo((IBinder) arg);
                    if (staticInfo != null) {
                        return staticInfo.isInternal;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        // Field mDisplayToken (or similar) -> resolve it to a token and query again.
        for (Field field : adapter.getClass().getDeclaredFields()) {
            final String name = field.getName();
            if (paramTypes == null && (name.equals("mDisplayToken") || name.endsWith("DisplayToken"))) {
                try {
                    field.setAccessible(true);
                    final Object value = field.get(adapter);
                    if (value instanceof IBinder) {
                        final var staticInfo =
                                SurfaceControlCompat.getStaticDisplayInfo((IBinder) value);
                        if (staticInfo != null) {
                            return staticInfo.isInternal;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        // Field mIsInternal-like.
        for (Field field : adapter.getClass().getDeclaredFields()) {
            if (field.getType() == boolean.class
                    && (field.getName().contains("IsInternal") || field.getName().contains("internal"))) {
                try {
                    field.setAccessible(true);
                    return field.getBoolean(adapter);
                } catch (Throwable ignored) {
                }
            }
        }
        // As a last resort, fall back to the first boolean constructor argument.
        if (paramTypes != null) {
            for (int i = 0; i < paramTypes.length; i++) {
                if (paramTypes[i] == boolean.class) {
                    if (i < args.size()) {
                        return Boolean.TRUE.equals(args.get(i));
                    }
                }
            }
        }
        return null;
    }

    private static boolean isInternalDevice(Object device) {
        if (device == null) return false;
        final Object staticInfo = readField(device, "mStaticDisplayInfo");
        if (staticInfo != null) {
            final boolean fromField = readBooleanField(staticInfo, "isInternal");
            if (fromField) return true;
        }
        // DisplayDeviceInfo.type == Display.TYPE_INTERNAL (1)
        Object info = invokeNoArg(device, "getDisplayDeviceInfo");
        if (info == null) {
            info = readField(device, "mInfo");
        }
        if (info != null) {
            final int type = readIntField(info, "type");
            if (type == 1) return true;
        }
        return false;
    }

    private static boolean isInternalDisplay(Object staticInfo, boolean fallback) {
        if (staticInfo == null) return fallback;
        final boolean fromField = readBooleanField(staticInfo, "isInternal");
        return fromField || fallback;
    }

    private static Object readField(Object target, String name) {
        if (target == null) return null;
        for (Class<?> clazz = target.getClass(); clazz != null; clazz = clazz.getSuperclass()) {
            try {
                final Field field = clazz.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(target);
            } catch (NoSuchFieldException ignored) {
            } catch (Throwable t) {
                return null;
            }
        }
        return null;
    }

    private static boolean readBooleanField(Object target, String name) {
        final Object value = readFieldValue(target, name);
        return value instanceof Boolean && (Boolean) value;
    }

    private static int readIntField(Object target, String name) {
        final Object value = readFieldValue(target, name);
        if (value instanceof Integer) return (Integer) value;
        return Integer.MIN_VALUE;
    }

    private static Object readFieldValue(Object target, String name) {
        if (target == null) return null;
        for (Class<?> clazz = target.getClass(); clazz != null; clazz = clazz.getSuperclass()) {
            try {
                final Field field = clazz.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(target);
            } catch (NoSuchFieldException ignored) {
            } catch (Throwable t) {
                return null;
            }
        }
        return null;
    }

    private static Object invokeNoArg(Object target, String methodName) {
        try {
            Method method = null;
            for (Class<?> clazz = target.getClass(); clazz != null; clazz = clazz.getSuperclass()) {
                try {
                    method = clazz.getDeclaredMethod(methodName);
                    break;
                } catch (NoSuchMethodException ignored) {
                }
            }
            if (method == null) return null;
            method.setAccessible(true);
            return method.invoke(target);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String readSystemProperty(String key) {
        try {
            final Class<?> systemProperties = Class.forName("android.os.SystemProperties");
            final Method get = systemProperties.getMethod("get", String.class);
            final Object value = get.invoke(null, key);
            return value == null ? "" : value.toString();
        } catch (Throwable t) {
            return "";
        }
    }
}
