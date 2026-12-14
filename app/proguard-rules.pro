# kotlinx.serialization keep rules
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keep,includedescriptorclasses class com.assistant.potowai.**$$serializer { *; }
-keepclassmembers class com.assistant.potowai.** {
    *** Companion;
    *** serializer(...);
}
-keepclasseswithmembers class com.assistant.potowai.** {
    kotlinx.serialization.KSerializer serializer(...);
}
