# Add project specific ProGuard rules here.
-keep class com.hchen.superlyricapi.** { *; }
-keep class io.github.proify.lyricon.** { *; }
-keep class com.superlyric2lyricon.BridgeManager { *; }
-keep class com.superlyric2lyricon.BridgeService { *; }

-dontwarn java.lang.reflect.AnnotatedType
-keepattributes SourceFile,LineNumberTable
