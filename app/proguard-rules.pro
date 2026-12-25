-keepclassmembers @kotlinx.serialization.Serializable class dev.moose1005.moeplus.** {
    *** Companion;
}
-keepclasseswithmembers class dev.moose1005.moeplus.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclassmembers,allowobfuscation,allowshrinking class kotlinx.coroutines.flow.FlowKt__LimitKt {
    *** *emitAbort$FlowKt__LimitKt(...);
}
