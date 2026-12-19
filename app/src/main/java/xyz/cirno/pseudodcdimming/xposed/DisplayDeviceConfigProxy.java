package xyz.cirno.pseudodcdimming.xposed;

import java.lang.reflect.Method;

public class DisplayDeviceConfigProxy {
    private final Object obj;
    private final Method getNitsFromBacklightMethod;

    public DisplayDeviceConfigProxy(Object obj) {
        this.obj = obj;
        Method m = null;
        try {
            m = obj.getClass().getDeclaredMethod("getNitsFromBacklight", float.class);
        } catch (NoSuchMethodException e) {
            try {
                m = obj.getClass().getMethod("getNitsFromBacklight", float.class);
            } catch (NoSuchMethodException ex) {
                throw new RuntimeException(ex);
            }
        }
        m.setAccessible(true);
        this.getNitsFromBacklightMethod = m;
    }

    float getNitsFromBacklight(float backlight) {
        try {
            var value = getNitsFromBacklightMethod.invoke(obj, backlight);
            if (value != null) {
                return (float) value;
            }
        } catch (Exception e) {
            // ignore
        }
        return -1;
    }
}
