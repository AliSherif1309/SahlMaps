# Keep explicit @Keep APIs
-keep @androidx.annotation.Keep class * { *; }
-keepclassmembers class * {
    @androidx.annotation.Keep <methods>;
    @androidx.annotation.Keep <fields>;
}

# Custom views inflated from XML layouts
-keep public class com.sahl.maps.ui.TripTrafficBarView {
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
    public <init>(android.content.Context, android.util.AttributeSet, int);
}

# MapLibre Native (JNI callbacks & GL renderers)
-keep class org.maplibre.** { *; }
-dontwarn org.maplibre.**

# Android Auto Car App Library (including Session#mCarContext reflection)
-keep class androidx.car.app.** { *; }

# Credential Manager & Google Identity
-keep class androidx.credentials.** { *; }
-keep class com.google.android.libraries.identity.googleid.** { *; }

-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
