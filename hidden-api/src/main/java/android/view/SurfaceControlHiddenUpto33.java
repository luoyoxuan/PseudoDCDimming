package android.view;

import android.os.IBinder;

/**
 * Stub for hidden SurfaceControl#getStaticDisplayInfo(IBinder) on API <= 33.
 * Only used at compile time; the real platform class is used at runtime.
 */
public final class SurfaceControlHiddenUpto33 {
    public static SurfaceControl$StaticDisplayInfo getStaticDisplayInfo(IBinder displayToken) {
        throw new RuntimeException("stub");
    }
}
