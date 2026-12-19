package xyz.cirno.pseudodcdimming.xposed;

import java.lang.reflect.Method;

public class BacklightAdapterProxy {
    private final Object adapter;
    private final Method setBacklightMethod;

    public BacklightAdapterProxy(Object adapter, Method setBacklightMethod) {
        this.adapter = adapter;
        this.setBacklightMethod = setBacklightMethod;
    }

    public void setBacklight(float sdrBacklight, float sdrNits, float backlight, float nits) {
        try {
            final int paramCount = setBacklightMethod.getParameterCount();
            if (paramCount == 5) {
                // HyperOS 4: 保留 galleryHdrBoost 原值（重放时用 false，与降级路径一致）
                setBacklightMethod.invoke(adapter, sdrBacklight, sdrNits, backlight, nits, false);
            } else {
                setBacklightMethod.invoke(adapter, sdrBacklight, sdrNits, backlight, nits);
            }
        } catch (Exception e) {
            // ignore
        }
    }
}
