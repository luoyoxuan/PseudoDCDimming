# Pseudo DC Dimming (HyperOS 4 / libxposed API 102 fork)

Enable alternative dimming mode (likely DC-like) on low brightness for some OLED displays by
using a software brightness gain.

This fork adapts [dantmnf/PseudoDCDimming](https://github.com/dantmnf/PseudoDCDimming) to:

- **Xiaomi HyperOS 4 (Android 17 / SDK 37)** — vendor `BacklightAdapter.setBacklight`
  overloads are discovered at runtime instead of being hard-coded, so the
  `(float, float, float, float, boolean galleryHdrBoost)` variant used by HyperOS is hooked
  together with any future overload.
- **libxposed API 102** (`io.github.libxposed:api:102.0.0`) — the modern Xposed module API.
  API 102 forbids the legacy `de.robv.android.xposed` bridge, so the whole module has been
  ported to `XposedModule` / `onSystemServerStarting` / `hook(...).intercept(...)` with plain
  `java.lang.reflect`.

## How it works

By limiting the minimum brightness and scaling down the output signal through a
degamma-gain-regamma transform, the actual display brightness matches the expected brightness
while maintaining a higher PWM frequency and duty cycle.

See `details.md` for the theory.

## Limitations

- Relies heavily on the manufacturer's calibration of screen brightness controls and response
  curves.
- May conflict with other color transform functions.
- May conflict with HDR content.

## Configuration

Use the high-speed shutter mode of the camera to amplify the stroboscopic effect, or use
professional instruments to measure the PWM frequency and duty cycle. Choose an acceptable
brightness value as the minimum hardware brightness.

## Building

Requirements: JDK 17, Android SDK 36.

```bash
gradle :app:assembleRelease
```

or push to GitHub and let `.github/workflows/build.yml` build it.

## Acknowledgements

- [dantmnf/PseudoDCDimming](https://github.com/dantmnf/PseudoDCDimming) — original project
- Inspired by [ztc1997/FakeDCBacklight](https://github.com/ztc1997/FakeDCBacklight)
- HyperOS 2 compatibility by [Kazurin-775](https://github.com/Kazurin-775)
- HyperOS 4 sample / reference: the "伪 DC 调光" build found on-device
