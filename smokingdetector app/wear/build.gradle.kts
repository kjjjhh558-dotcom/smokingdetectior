plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.yourdomain.smokingdetector"
    // ▼▼▼ compileSdk 버전을 36으로 업데이트 ▼▼▼
    compileSdk = 36

    defaultConfig {
        applicationId = "com.yourdomain.smokingdetector.wear"
        minSdk = 30
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    // ▼▼▼ 라이브러리 버전들을 최신으로 업데이트 ▼▼▼
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.lifecycle:lifecycle-livedata-ktx:2.8.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")
    implementation("androidx.localbroadcastmanager:localbroadcastmanager:1.1.0")
    implementation("com.google.code.gson:gson:2.10.1")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.18.0")
    implementation("androidx.activity:activity-ktx:1.9.0")
    implementation(libs.play.services.wearable)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation("androidx.health:health-services-client:1.1.0-alpha05")
    implementation("com.google.guava:listenablefuture:1.0")
    implementation("androidx.concurrent:concurrent-futures:1.3.0")
    implementation("com.google.guava:guava:31.0.1-android")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-guava:1.7.3")
    implementation("com.google.android.gms:play-services-wearable:18.1.0")
    implementation("androidx.work:work-runtime-ktx:2.9.0")
// Health Services (이미 있으시겠지만, Worker에서 사용하기 위해 필요합니다)
    implementation("androidx.health:health-services-client:1.1.0-alpha03")
}