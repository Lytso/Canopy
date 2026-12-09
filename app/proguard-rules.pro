# Lytso Shelter ProGuard / R8 rules
-keep class net.typeblog.shelter.util.ApplicationInfoWrapper { *; }
-keep class net.typeblog.shelter.util.UriForwardProxy { *; }
-keep class net.typeblog.shelter.services.** implements android.os.IInterface { *; }
-keep class net.typeblog.shelter.util.** implements android.os.IInterface { *; }
-keepclassmembers class * implements android.os.Parcelable {
    public static final ** CREATOR;
}
-keep class net.typeblog.shelter.ui.SettingsFragment { *; }
-keep class net.typeblog.shelter.receivers.** { *; }
-keep class net.typeblog.shelter.tiles.** { *; }
-keep class net.typeblog.shelter.util.ShelterShellService { *; }
-keep class rikka.shizuku.** { *; }
-keep class rikka.sui.** { *; }
