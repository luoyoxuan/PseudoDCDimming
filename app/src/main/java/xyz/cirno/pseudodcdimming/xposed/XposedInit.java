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
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedModule;
import xyz.cirno.pseudodcdimming.BacklightRequest;
import xyz.cirno.pseudodcdimming.BuildConfig;
import xyz.cirno.pseudodcdimming.IBacklightOverrideService;
import xyz.cirno.pseudodcdimming.ServiceDiscovery;
import xyz.cirno.pseudodcdimming.ServiceDiscoveryResult;

public class XposedInit extends XposedModule {
    private static final String TAG = "PseudoDcBacklight.Xposed";

    // 原 XposedHelpers 附加实例字段，在 API 102 下用弱引用 Map 等价实现
    private final Map<Object, Boolean> isInternalMap = Collections.synchronizedMap(new WeakHashMap<>());

    // 提升为字段，热重载时新代码需要重新创建并替换
    private volatile ClassLoader currentClassLoader;
    private volatile BacklightOverrideService overrideService;
    private volatile XposedInterface.HookHandle handleLocalDisplayDevice;
    private volatile XposedInterface.HookHandle handleBacklightAdapterCtor;
    private volatile XposedInterface.HookHandle handleSetBacklight;
    private volatile XposedInterface.HookHandle handleOnTransact;

    @Override
    public void onSystemServerStarting(SystemServerStartingParam param) {
        try {
            init(param.getClassLoader());
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "failed to init hooks", t);
        }
    }

    /**
     * 旧一代代码里执行。返回 true 表示允许热重载。
     * 必须在这里停掉模块自己的线程/回调并清掉对系统对象的引用，
     * 否则旧类加载器会被钉住，热重载后内存泄漏、旧钩子残留。
     */
    @Override
    public boolean onHotReloading(HotReloadingParam param) {
        try {
            final var svc = overrideService;
            if (svc != null) {
                svc.shutdown();
            }
            // 清掉内部屏标记，避免旧实例引用被系统对象持有
            isInternalMap.clear();
            // 显式摘掉旧钩子，让新代码干净地重新安装
            unhookQuietly(handleSetBacklight);
            unhookQuietly(handleBacklightAdapterCtor);
            unhookQuietly(handleLocalDisplayDevice);
            unhookQuietly(handleOnTransact);
            handleSetBacklight = null;
            handleBacklightAdapterCtor = null;
            handleLocalDisplayDevice = null;
            handleOnTransact = null;
            overrideService = null;
            log(Log.INFO, TAG, "onHotReloading: hooks and service released");
            return true;
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "onHotReloading rejected due to error", t);
            return false;
        }
    }

    /**
     * 新一代代码里执行。旧钩子已由 onHotReloading 摘除，
     * 这里重新安装全部钩子并重建服务（远程偏好会重新读取）。
     */
    @Override
    public void onHotReloaded(HotReloadedParam param) {
        try {
            // 默认实现会 unhook 旧句柄；我们已在 onHotReloading 摘过，这里清一下残留
            param.getOldHookHandles().forEach(XposedInterface.HookHandle::unhook);
        } catch (Throwable ignored) {
        }
        try {
            init(currentClassLoader);
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "failed to re-init hooks after hot reload", t);
        }
    }

    private void unhookQuietly(XposedInterface.HookHandle handle) {
        if (handle == null) return;
        try {
            handle.unhook();
        } catch (Throwable ignored) {
        }
    }

    private void init(ClassLoader classLoader) throws Exception {
        this.currentClassLoader = classLoader;
        if (Build.VERSION.SDK_INT >= 34) {
            DisplayControlProxy.initialize(classLoader);
        }

        final var overrideService = new BacklightOverrideService(classLoader, getRemotePreferences("config"));
        this.overrideService = overrideService;

        final var localDisplayDevice = loadClass("com.android.server.display.LocalDisplayAdapter$LocalDisplayDevice", classLoader);
        final var backlightAdapter = loadClass("com.android.server.display.LocalDisplayAdapter$BacklightAdapter", classLoader);
        final var localDisplayAdapter = loadClass("com.android.server.display.LocalDisplayAdapter", classLoader);

        // 4 参数 setBacklight(float, float, float, float)
        Method backlightAdapter_setBacklight = findMethod(backlightAdapter, "setBacklight",
                float.class, float.class, float.class, float.class);

        // 样本：HyperOS 4 走 5 参数 setBacklight(float, float, float, float, boolean)
        Method hookTarget = backlightAdapter_setBacklight;
        String miuiVersion = getSystemProperty(classLoader, "ro.mi.os.version.name");
        if ("OS4.0".equals(miuiVersion)) {
            try {
                Method miui = findMethod(backlightAdapter, "setBacklight",
                        float.class, float.class, float.class, float.class, boolean.class);
                log(Log.INFO, TAG, "HyperOS 4 detected, using dedicated hook target");
                hookTarget = miui;
            } catch (NoSuchMethodException e) {
                log(Log.INFO, TAG, "HyperOS 4 detected, but dedicated hook target not found; ignoring");
            }
        }
        final Method target = hookTarget;

        // LocalDisplayDevice 构造器
        Constructor<?> localDisplayDeviceCtor = findConstructor(localDisplayDevice,
                localDisplayAdapter,
                IBinder.class,
                long.class,
                loadClass("android.view.SurfaceControl$StaticDisplayInfo", classLoader),
                loadClass("android.view.SurfaceControl$DynamicDisplayInfo", classLoader),
                loadClass("android.view.SurfaceControl$DesiredDisplayModeSpecs", classLoader),
                boolean.class);
        handleLocalDisplayDevice = hook(localDisplayDeviceCtor)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .intercept(chain -> {
                    final Object self = chain.getThisObject();
                    Object result = chain.proceed();
                    try {
                        final var displayDeviceConfig = new DisplayDeviceConfigProxy(
                                callMethod(self, "getDisplayDeviceConfig"));
                        overrideService.lateInitialize(displayDeviceConfig);
                    } catch (Throwable ignored) {
                    }
                    return result;
                });

        // BacklightAdapter 构造器
        final var surfaceControlProxy = loadClass(
                "com.android.server.display.LocalDisplayAdapter$SurfaceControlProxy", classLoader);
        Constructor<?> backlightAdapterCtor = findConstructor(backlightAdapter,
                IBinder.class,
                boolean.class,
                surfaceControlProxy);
        handleBacklightAdapterCtor = hook(backlightAdapterCtor)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .intercept(chain -> {
                    Object result = chain.proceed();
                    try {
                        final var token = (IBinder) chain.getArg(0);
                        final var staticInfo = SurfaceControlCompat.getStaticDisplayInfo(token);
                        if (staticInfo != null) {
                            isInternalMap.put(chain.getThisObject(), staticInfo.isInternal);
                            if (staticInfo.isInternal) {
                                overrideService.backlightAdapter =
                                        new BacklightAdapterProxy(chain.getThisObject(), target);
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    return result;
                });

        // setBacklight（原始 void 方法，返回值被框架忽略）
        handleSetBacklight = hook(target)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .intercept(chain -> {
                    final Object thisObject = chain.getThisObject();
                    final Boolean isInternal = isInternalMap.get(thisObject);
                    if (isInternal == null || !isInternal) {
                        return chain.proceed();
                    }
                    try {
                        final float requestSdrBacklight = (float) chain.getArg(0);
                        final float requestSdrNits = (float) chain.getArg(1);
                        final float requestBacklight = (float) chain.getArg(2);
                        final float requestNits = (float) chain.getArg(3);

                        var request = new BacklightRequest(requestSdrBacklight, requestSdrNits, requestBacklight, requestNits);
                        var prevOverride = overrideService.getLastBacklightOverrideState();
                        var overrideState = overrideService.getOverrideBacklightAndGain(request);
                        var overrideBacklight = overrideState.overrideRequest;

                        final Object[] newArgs = chain.getArgs().toArray();
                        newArgs[0] = overrideBacklight.sdrBacklightLevel;
                        newArgs[1] = overrideBacklight.sdrBacklightNits;
                        newArgs[2] = overrideBacklight.backlightLevel;
                        newArgs[3] = overrideBacklight.backlightNits;

                        log(Log.DEBUG, TAG, String.format(Locale.ROOT,
                                "setBacklight(%f->%f, %f->%f, %f->%f, %f->%f)",
                                requestSdrBacklight, overrideBacklight.sdrBacklightLevel,
                                requestSdrNits, overrideBacklight.sdrBacklightNits,
                                requestBacklight, overrideBacklight.backlightLevel,
                                requestNits, overrideBacklight.backlightNits));

                        float lateGain = -1.0f;
                        if (overrideBacklight.backlightLevel > prevOverride.overrideRequest.backlightLevel) {
                            // 硬件亮度升高：先设增益（变暗），再调亮度（变亮）
                            overrideService.setTransformGain(overrideState.gain);
                        } else {
                            // 硬件亮度降低：先调亮度（变暗），后设增益（变亮），避免亮闪
                            lateGain = overrideState.gain;
                        }

                        Object result = chain.proceed(newArgs);

                        if (lateGain > 0.0f) {
                            overrideService.setTransformGain(lateGain);
                        }
                        overrideService.notifyAllListeners();
                        return result;
                    } catch (Throwable t) {
                        log(Log.ERROR, TAG, "setBacklight hook failed, falling back", t);
                        return chain.proceed();
                    }
                });

        // IDisplayManager$Stub.onTransact 处理 ServiceDiscovery
        final var binderServiceClass = loadClass(
                "com.android.server.display.DisplayManagerService$BinderService", classLoader);
        Method onTransact = findMethod(
                loadClass("android.hardware.display.IDisplayManager$Stub", classLoader),
                "onTransact", int.class, Parcel.class, Parcel.class, int.class);
        handleOnTransact = hook(onTransact)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .intercept(chain -> {
                    try {
                        if (!chain.getThisObject().getClass().equals(binderServiceClass)) {
                            return chain.proceed();
                        }
                        final int code = (int) chain.getArg(0);
                        if (code != ServiceDiscovery.TRANSACTION_SERVICE_DISCOVERY) {
                            return chain.proceed();
                        }
                        final Parcel reply = (Parcel) chain.getArg(2);

                        final var pmb = ServiceManager.getService("package");
                        if (pmb == null) {
                            // PMS 尚未就绪，交给原方法
                            return chain.proceed();
                        }
                        final int uid = Binder.getCallingUid();
                        final var pm = IPackageManager.Stub.asInterface(pmb);
                        final var callingPackage = pm.getNameForUid(uid);
                        if (!BuildConfig.APPLICATION_ID.equals(callingPackage)) {
                            return chain.proceed();
                        }
                        if (reply == null) {
                            return false;
                        }
                        final var response = new ServiceDiscoveryResult();
                        response.version = IBacklightOverrideService.VERSION;
                        response.service = overrideService.binderService.asBinder();
                        response.writeToParcel(reply, Parcelable.PARCELABLE_WRITE_RETURN_VALUE);
                        return true;
                    } catch (Throwable t) {
                        log(Log.ERROR, TAG, "onTransact hook failed", t);
                        return chain.proceed();
                    }
                });
    }

    private static Class<?> loadClass(String name, ClassLoader cl) throws ClassNotFoundException {
        try {
            return Class.forName(name, false, cl);
        } catch (ClassNotFoundException e) {
            return cl.loadClass(name);
        }
    }

    private static Method findMethod(Class<?> cl, String name, Class<?>... params) throws NoSuchMethodException {
        try {
            Method m = cl.getDeclaredMethod(name, params);
            m.setAccessible(true);
            return m;
        } catch (NoSuchMethodException e) {
            Method m = cl.getMethod(name, params);
            m.setAccessible(true);
            return m;
        }
    }

    private static Constructor<?> findConstructor(Class<?> cl, Class<?>... params) throws NoSuchMethodException {
        try {
            Constructor<?> c = cl.getDeclaredConstructor(params);
            c.setAccessible(true);
            return c;
        } catch (NoSuchMethodException e) {
            Constructor<?> c = cl.getConstructor(params);
            c.setAccessible(true);
            return c;
        }
    }

    private static Object callMethod(Object target, String name, Object... args) throws Throwable {
        Class<?> cl = target.getClass();
        for (Method m : cl.getMethods()) {
            if (m.getName().equals(name) && m.getParameterCount() == args.length) {
                m.setAccessible(true);
                return m.invoke(target, args);
            }
        }
        for (Method m : cl.getDeclaredMethods()) {
            if (m.getName().equals(name) && m.getParameterCount() == args.length) {
                m.setAccessible(true);
                return m.invoke(target, args);
            }
        }
        throw new NoSuchMethodException(name);
    }

    private static String getSystemProperty(ClassLoader cl, String key) {
        try {
            Class<?> sysProp = Class.forName("android.os.SystemProperties", false, cl);
            Method get = sysProp.getDeclaredMethod("get", String.class);
            get.setAccessible(true);
            Object value = get.invoke(null, key);
            return value == null ? "" : value.toString();
        } catch (Throwable t) {
            return "";
        }
    }
}
