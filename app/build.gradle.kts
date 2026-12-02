import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.google.services)
}

// Optional TURN relay for calls, kept out of git in local.properties:
//   turn.urls=turn:example.com:3478,turns:example.com:443?transport=tcp
//   turn.username=...
//   turn.password=...
val localProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

fun quoted(key: String): String =
    "\"" + localProperties.getProperty(key, "").replace("\\", "\\\\").replace("\"", "\\\"") + "\""

// Google sign-in needs the web OAuth client (client_type 3) from google-services.json. It is only
// there once Google sign-in is enabled in the Firebase console and the file is downloaded again;
// until then this is empty and the app hides its Google buttons instead of failing to build.
val googleWebClientId: String = run {
    // Read through providers so the configuration cache notices when the file changes.
    val text = providers.fileContents(layout.projectDirectory.file("google-services.json"))
        .asText.orNull ?: return@run ""
    val json = groovy.json.JsonSlurper().parseText(text) as Map<*, *>
    (json["client"] as? List<*>).orEmpty()
        .flatMap { ((it as Map<*, *>)["oauth_client"] as? List<*>).orEmpty() }
        .map { it as Map<*, *> }
        .firstOrNull { it["client_type"].toString() == "3" }
        ?.get("client_id")?.toString() ?: ""
}

android {
    namespace = "com.example.talkflow"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.example.talkflow"
        minSdk = 24
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        buildConfigField("String", "TURN_URLS", quoted("turn.urls"))
        buildConfigField("String", "TURN_USERNAME", quoted("turn.username"))
        buildConfigField("String", "TURN_PASSWORD", quoted("turn.password"))
        buildConfigField("String", "GOOGLE_WEB_CLIENT_ID", "\"$googleWebClientId\"")
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        release {
            optimization {
                enable = true
                packageScope = setOf("androidx.**", "kotlin.**", "kotlinx.**")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(libs.activity.ktx)
    implementation(libs.appcompat)
    implementation(libs.constraintlayout)
    implementation(libs.swiperefreshlayout)
    implementation(libs.material)
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.auth)
    implementation(libs.firebase.firestore)
    implementation(libs.firebase.messaging)
    implementation(libs.work.runtime)
    implementation(libs.lifecycle.process)
    implementation(libs.emoji2.emojipicker)
    implementation(libs.exifinterface)
    implementation(libs.webrtc)
    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)
    implementation(libs.camera.video)
    implementation(libs.camera.view)
    implementation(libs.credentials)
    implementation(libs.credentials.play.services.auth)
    implementation(libs.googleid)
    implementation(libs.libphonenumber)
    implementation(libs.play.services.nearby)
    testImplementation(libs.junit)
    androidTestImplementation(libs.espresso.core)
    androidTestImplementation(libs.ext.junit)
}