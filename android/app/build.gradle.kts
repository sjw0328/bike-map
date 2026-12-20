plugins { id("com.android.application") }

// 저장소 루트의 웹 파일(index.html, logos, profiles)을 빌드할 때마다 앱 안으로 복사
val webDir = layout.buildDirectory.dir("generated/web")
val copyWeb by tasks.registering(Copy::class) {
    from(rootDir.parentFile) {
        include("index.html", "logos/**", "profiles/**")
    }
    filesMatching("index.html") {
        filter { it.replace("<head>", "<head><script src=\"app-shim.js\"></script>") }
    }
    into(webDir)
}

android {
    namespace = "io.github.sjw0328.bikemap"
    compileSdk = 34
    defaultConfig {
        applicationId = "io.github.sjw0328.bikemap"
        minSdk = 26
        targetSdk = 34
        versionCode = 7
        versionName = "1.6"
    }
    val ks = System.getenv("BIKE_KEYSTORE")
    signingConfigs {
        if (ks != null) create("release") {
            storeFile = file(ks)
            storePassword = System.getenv("BIKE_KS_PASS")
            keyAlias = "bike"
            keyPassword = System.getenv("BIKE_KS_PASS")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (ks != null) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
    }
    sourceSets["main"].assets.srcDir(webDir)
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
tasks.named("preBuild") { dependsOn(copyWeb) }

dependencies { implementation("androidx.webkit:webkit:1.12.1") }
