# Keep app models, DTOs, Room entities, and Retrofit interfaces for Gson / reflection
-keep class kg.comfort.path.Point { *; }
-keep class kg.comfort.path.Obstacle { *; }
-keep class kg.comfort.path.Walk { *; }
-keep class kg.comfort.path.Sun { *; }
-keep class kg.comfort.path.Hit { *; }
-keep class kg.comfort.path.Place { *; }
-keep class kg.comfort.path.Purchase { *; }
-keep class kg.comfort.path.Saved { *; }
-keep class kg.comfort.path.Workout { *; }
-keep class kg.comfort.path.TrackPoint { *; }
-keep class kg.comfort.path.KmSplit { *; }
-keep class kg.comfort.path.SegmentEffort { *; }
-keep class kg.comfort.path.ActivityType { *; }
-keep class kg.comfort.path.GhostMode { *; }
-keep class kg.comfort.path.FriendActivity { *; }
-keep class kg.comfort.path.FriendPin { *; }
-keep class kg.comfort.path.BlinkPing { *; }
-keep class kg.comfort.path.BlinkProfile { *; }
-keep class kg.comfort.path.Summary { *; }
-keep class kg.comfort.path.Leg { *; }
-keep class kg.comfort.path.Trip { *; }
-keep class kg.comfort.path.Answer { *; }
-keep class kg.comfort.path.Geometry { *; }
-keep class kg.comfort.path.Feature { *; }
-keep class kg.comfort.path.Hits { *; }
-keep class kg.comfort.path.WeatherCurrent { *; }
-keep class kg.comfort.path.WeatherResponse { *; }
-keep class kg.comfort.path.AirQualityCurrent { *; }
-keep class kg.comfort.path.AirQualityResponse { *; }
-keep class kg.comfort.path.BishkekWeather { *; }
-keep class kg.comfort.path.SeasonMode { *; }
-keep interface kg.comfort.path.Router { *; }
-keep interface kg.comfort.path.Photon { *; }
-keep interface kg.comfort.path.OpenMeteoWeather { *; }
-keep interface kg.comfort.path.OpenMeteoAirQuality { *; }
-keep class kg.comfort.path.App { *; }
-keep class kg.comfort.path.CatalogWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# Keep generic signatures for Gson / Retrofit
-keepattributes Signature,InnerClasses,EnclosingMethod
-keepattributes RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations

# Retrofit
-keepclassmembers,allowshrinking,allowobfuscation interface * {
    @retrofit2.http.* <methods>;
}
-dontwarn org.codehaus.mojo.animal_sniffer.IgnoreJRERequirement
-dontwarn javax.annotation.**
-dontwarn kotlin.Unit
-dontwarn retrofit2.KotlinExtensions
-dontwarn retrofit2.KotlinExtensions$*
-dontwarn okhttp3.**
-dontwarn okio.**
