plugins {
 id("com.android.application") version "8.13.1"
 id("org.jetbrains.kotlin.android") version "2.2.10"
 id("org.jetbrains.kotlin.plugin.compose") version "2.2.10"
 id("org.jetbrains.kotlin.kapt") version "2.2.10"
 id("com.google.dagger.hilt.android") version "2.57.2"
}
android {
 namespace="kg.comfort.path"
 compileSdk=36
 defaultConfig { applicationId="kg.comfort.path"; minSdk=26; targetSdk=35; versionCode=1; versionName="1.0"; testInstrumentationRunner="androidx.test.runner.AndroidJUnitRunner" }
 buildFeatures { compose=true }
 compileOptions { sourceCompatibility=JavaVersion.VERSION_17; targetCompatibility=JavaVersion.VERSION_17 }
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
dependencies {
 implementation("com.google.dagger:hilt-android:2.57.2")
 kapt("com.google.dagger:hilt-compiler:2.57.2")
 implementation(platform("androidx.compose:compose-bom:2024.09.00"))
 implementation("androidx.compose.material3:material3")
 implementation("androidx.activity:activity-compose:1.10.1")
 implementation("androidx.navigation:navigation-compose:2.8.9")
 implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
 implementation("org.maplibre.gl:android-sdk:11.8.0")
 implementation("androidx.room:room-runtime:2.8.4")
 kapt("androidx.room:room-compiler:2.8.4")
 implementation("androidx.work:work-runtime-ktx:2.10.1")
 implementation("com.squareup.retrofit2:retrofit:2.11.0")
 implementation("com.squareup.retrofit2:converter-gson:2.11.0")
 implementation("androidx.datastore:datastore-preferences:1.1.1")
 implementation("io.coil-kt:coil-compose:2.7.0")
 testImplementation("junit:junit:4.13.2")
 testImplementation("org.mockito:mockito-core:5.14.2")
 androidTestImplementation(platform("androidx.compose:compose-bom:2024.09.00"))
 androidTestImplementation("androidx.compose.ui:ui-test-junit4")
 androidTestImplementation("androidx.test:runner:1.6.2")
 debugImplementation("androidx.compose.ui:ui-test-manifest")
}
