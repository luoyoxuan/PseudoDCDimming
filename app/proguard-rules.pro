# Add project specific ProGuard rules here.

# libxposed API 102: keep module entry classes and rewrite the init list when obfuscated.
-dontwarn io.github.libxposed.annotation.**
-adaptresourcefilecontents META-INF/xposed/java_init.list
-keep,allowoptimization,allowobfuscation public class * extends io.github.libxposed.api.XposedModule {
    public <init>();
}
