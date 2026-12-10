# LSPosed / libxposed 入口：按类名从 java_init.list 与 assets/xposed_init 加载，不能被重命名或裁剪。
-keep class dev.wristkit.UnifiedModule { *; }
-keep class dev.wristkit.LSPatchBridge { *; }
-keep class dev.wristkit.DetailTrimModule { *; }
# 手表联动引擎：CalendarAlarmBridge 等按类名反射加载（loadClass），整个包保留。
-keep class bridge.watchlink.hyperos.** { *; }

# 注入到宿主进程的桥接代码：部分成员通过反射/框架回调访问，整体保留最稳妥。
# 这部分代码量很小，真正的体积在 Compose 与 Kotlin 运行时上。
-keep class dev.wristkit.wristlive.** { *; }
-keep class dev.wristkit.wristlink.** { *; }
-keep class dev.wristkit.LinkageDiagnostics { *; }
-keep class dev.wristkit.DiagLogger { *; }

# 框架会回调这些接口方法，签名必须保留。
-keep interface io.github.libxposed.api.XposedInterface$Hooker { *; }
-keep class * implements io.github.libxposed.api.XposedInterface$Hooker { public *; }
-keep class * extends io.github.libxposed.api.XposedModule { *; }

-keepattributes Signature,Exceptions,InnerClasses,EnclosingMethod,AnnotationDefault
-keepattributes *Annotation*
