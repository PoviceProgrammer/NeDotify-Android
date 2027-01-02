# Room, Media3, WorkManager and Compose ship their own consumer rules.
# Retain source information for useful crash reports; mapping files stay local.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Strip verbose/debug logging calls in release builds while keeping i/w/e/wtf diagnostics.
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}
