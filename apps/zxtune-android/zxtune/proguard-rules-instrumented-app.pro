# The test APK calls these symbols in the app's Kotlin runtime. App R8 cannot see those calls.
-keep class kotlin.LazyKt { *; }
-keep class kotlin.coroutines.intrinsics.IntrinsicsKt { *; }
-keep class kotlinx.coroutines.TimeoutKt {
    public static java.lang.Object withTimeout(long, kotlin.jvm.functions.Function2, kotlin.coroutines.Continuation);
}
