# kotlinx.serialization keeps its generated serializers via its own consumer rules.
-dontwarn org.slf4j.**

# WorkManager (inbox checks in the background) builds its Room database by reflection
-keep class * extends androidx.room.RoomDatabase { <init>(); }
-keep class androidx.work.impl.WorkDatabase_Impl { *; }
-keep class * extends androidx.work.ListenableWorker { public <init>(android.content.Context, androidx.work.WorkerParameters); }
