plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.eldercare.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.eldercare.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }

    buildFeatures {
        compose = true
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
    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.health.connect:connect-client:1.1.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("androidx.work:work-runtime-ktx:2.9.1")

    testImplementation("junit:junit:4.13.2")
}


// ---- 中文路径绕过（第二处）----
// Gradle 测试 worker 在中文路径下加载测试类会 ClassNotFoundException。
// 对策：测试前把编译产物同步到 ASCII 目录；必须在 afterEvaluate 里覆盖
// testClassesDirs/classpath —— AGP 会在它自己的 afterEvaluate 里重置这两个属性。
val asciiTestBin = File("D:/Android/eldercare-testbin")
val syncTestBin by tasks.registering(Sync::class) {
    dependsOn("compileDebugUnitTestKotlin")
    from(layout.buildDirectory.dir("tmp/kotlin-classes/debugUnitTest")) { into("test") }
    from(layout.buildDirectory.dir("tmp/kotlin-classes/debug")) { into("main") }
    into(asciiTestBin)
}
afterEvaluate {
    tasks.withType<Test>().configureEach {
        if (name.contains("Debug")) {
            dependsOn(syncTestBin)
            testClassesDirs = files(File(asciiTestBin, "test"))
            classpath = files(File(asciiTestBin, "test"), File(asciiTestBin, "main")) +
                classpath.filter { !it.absolutePath.contains("手机软件") }
        }
    }
}
