# 伪 DC 调光（HyperOS 4 / libxposed API 102 适配版）

在低亮度下通过软件亮度增益为部分 OLED 屏幕启用替代调光模式（接近 DC 调光）。

本分支基于 [dantmnf/PseudoDCDimming](https://github.com/dantmnf/PseudoDCDimming) 适配：

- **小米 HyperOS 4（Android 17 / SDK 37）**——运行时扫描并 hook `BacklightAdapter` 上
  **所有** `setBacklight` 重载（前四个参数为 float），因此 HyperOS 的
  `(float, float, float, float, boolean galleryHdrBoost)` 以及未来新增的重载都能生效，
  不再依赖硬编码签名。
- **libxposed API 102**（`io.github.libxposed:api:102.0.0`）——新一代 Xposed 模块 API。
  API 102 禁止调用旧版 `de.robv.android.xposed`，因此整个模块已迁移到
  `XposedModule` / `onSystemServerStarting` / `hook(...).intercept(...)`，反射全部改为
  标准 `java.lang.reflect`。

## 工作原理

通过限制最低亮度，并用去 gamma-增益-再 gamma 变换压低输出信号，使实际显示亮度与期望亮度
一致，同时保持更高的 PWM 频率与占空比。

原理细节见 `details.zh.md`。

## 限制

- 高度依赖厂商对屏幕亮度控件与响应曲线的校准。
- 可能与其他色彩变换功能冲突。
- 可能与 HDR 内容冲突。

## 配置

用相机高速快门放大频闪效应，或用专业仪器测量 PWM 频率与占空比，选择一个可接受的最低
硬件亮度。

## 构建

需要 JDK 17、Android SDK 36。

```bash
gradle :app:assembleRelease
```

或推送到 GitHub，由 `.github/workflows/build.yml` 自动构建。

## 致谢

- [dantmnf/PseudoDCDimming](https://github.com/dantmnf/PseudoDCDimming) — 原项目
- 灵感来自 [ztc1997/FakeDCBacklight](https://github.com/ztc1997/FakeDCBacklight)
- HyperOS 2 兼容性由 [Kazurin-775](https://github.com/Kazurin-775) 贡献
- HyperOS 4 参考样本：设备上的「伪 DC 调光」构建
