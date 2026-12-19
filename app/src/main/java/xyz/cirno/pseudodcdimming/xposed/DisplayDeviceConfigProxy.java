package xyz.cirno.pseudodcdimming.xposed;

import java.lang.reflect.Method;

public class DisplayDeviceConfigProxy {
    private final Object obj;
    private final Method getNitsFromBacklightMethod;

    public DisplayDeviceConfigProxy(Object obj) {
        this.obj = obj;
        try {
            getNitsFromBacklightMethod = obj.getClass().getDeclaredMethod("getNitsFromBacklight", float.class);
            getNitsFromBacklightMethod.setAccessible(true);
        } catch (Exception e) {
            try {
                getNitsFromBacklightMethod = obj.getClass().getMethod("getNitsFromBacklight", float.class);
                getNitsFromBacklightMethod.setAccessible(true);
            } catch (Exception ex) {
                throw new RuntimeException(ex);
            }
        }
    }

    float getNitsFromBacklight(float backlight) {
        try {
            var value = getNitsFromBacklightMethod.invoke(obj, backlight);
            if (value != null) {
                return (float)value;
            }
        } catch (Exception e) {
            // ignore
        }
        return -1;
    }
}
