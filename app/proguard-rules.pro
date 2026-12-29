# The finite root helper is loaded by app_process from the installed base APK.
-keep class dev.voxvargr.automation.BrightnessHelper { public static void main(java.lang.String[]); }
-keep class dev.voxvargr.automation.PixelLightRootService { *; }
-keep class dev.voxvargr.automation.PixelLightShizukuService { *; }
-keep class dev.voxvargr.automation.IPixelLightService$Stub { *; }
-keep class dev.voxvargr.automation.IPixelLightSignals$Stub { *; }
