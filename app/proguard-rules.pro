# Proguard rules for FindItCampus
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# Room entities and DAOs
-keepclassmembers class * {
    @androidx.room.* <methods>;
}

# Preserve Firestore DTOs deserialized via reflection (DocumentSnapshot.toObject)
-keep class com.lpu.finditcampus.data.remote.dto.** { *; }
-keepclassmembers class com.lpu.finditcampus.data.remote.dto.** { *; }
-keepclassmembers class * {
    @com.google.firebase.firestore.ServerTimestamp <fields>;
    @com.google.firebase.firestore.PropertyName <fields>;
    @com.google.firebase.firestore.Exclude <fields>;
}

# Preserve domain models & enums referenced by DTOs
-keep enum com.lpu.finditcampus.domain.model.** { *; }
-keep class com.lpu.finditcampus.domain.model.** { *; }
