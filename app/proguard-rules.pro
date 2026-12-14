# kotlinx.serialization keep rules
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keep,includedescriptorclasses class com.assistant.**$$serializer { *; }
-keepclassmembers class com.assistant.** {
    *** Companion;
    *** serializer(...);
}
-keepclasseswithmembers class com.assistant.** {
    kotlinx.serialization.KSerializer serializer(...);
}
