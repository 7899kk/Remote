import java.util.zip.ZipFile

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "dev.signal.remote"
    compileSdk = 36
    buildToolsVersion = "35.0.0"
    defaultConfig {
        minSdk = 26
        targetSdk = 36
        versionCode = 33
        versionName = "2.2.0"
        applicationId = "dev.signal.remote"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // The name the TV shows in its own device list, and the name below the icon.
        resValue("string", "app_name", "Remote")
        buildConfigField("String", "REMOTE_APP_NAME", "\"Remote\"")
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            isDebuggable = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Test builds are signed with the local debug key. No key or password is kept in the repo.
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging {
        // Compose supplies this prebuilt library without debug symbols.
        jniLibs.keepDebugSymbols += "**/libandroidx.graphics.path.so"
        resources.excludes += setOf("META-INF/DEPENDENCIES", "META-INF/versions/9/OSGI-INF/MANIFEST.MF")
    }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material)
    implementation(libs.compose.icons)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.compose)
    implementation(libs.core)
    implementation(libs.splash)
    implementation(libs.okhttp)
    implementation(libs.security)
    implementation(libs.errorprone)
    implementation(libs.coroutines)
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("com.squareup.okhttp3:mockwebserver:${libs.versions.okhttp.get()}")
    androidTestImplementation("com.squareup.okhttp3:okhttp-tls:${libs.versions.okhttp.get()}")
}

// ---------------------------------------------------------------------------
// Supply-chain guard.
//
// Every build proves three things before an APK is accepted:
//   1. No source file can run other code, read a device identifier, or watch the user.
//   2. No source file points at a host outside the small list this app needs.
//   3. The packaged APK holds only the known entries and no foreign payload or tracker host.
//
// A failure stops the build, so a hacked library, a dropped file or a copied snippet cannot ship.
// ---------------------------------------------------------------------------

val bannedCode = listOf(
    // Run other programs or load other code at runtime.
    "Runtime.getRuntime", "ProcessBuilder", "exec(", "DexClassLoader", "PathClassLoader",
    "InMemoryDexClassLoader", "Class.forName", "System.loadLibrary", "System.load(",
    "dalvik.system", "java.lang.reflect", "newInstance(",
    // Run inside another app, read the screen, or capture the device.
    "WebView", "JavascriptInterface", "setJavaScriptEnabled", "AccessibilityService",
    "MediaProjection", "DeviceAdminReceiver", "ContentObserver", "NotificationListenerService",
    // Read messages, contacts, location, identifiers or the clipboard.
    "SmsManager", "ContactsContract", "LocationManager", "getDeviceId", "getImei",
    "getSubscriberId", "getAndroidId", "getMacAddress", "ClipboardManager", "Settings.Secure"
)

val bannedHosts = listOf(
    "workers.dev", "cloudflare", "ngrok", "pastebin", "telegram", "t.me/", "discord",
    "webhook", "bit.ly", "tinyurl", "firebase", "google-analytics", "googletagmanager",
    "facebook", "appsflyer", "adjust.com", "amplitude", "mixpanel", "sentry", "crashlytics",
    "onesignal", "bugsnag", "datadoghq", "hotjar", "segment.io"
)

val allowedHosts = setOf(
    "schemas.android.com", "www.w3.org", "xmlpull.org", "issuetracker.google.com",
    "youtrack.jetbrains.com", "goo.gle", "cloud.google.com", "services.gradle.org",
    "docs.gradle.org", "help.gradle.org", "www.apache.org", "github.com", "gradle.org",
    "www.netflix.com", "app.primevideo.com", "www.youtube.com", "www.hotstar.com"
)

val allowedSourceExtensions = setOf("kt", "xml", "png", "webp", "jpg", "jpeg", "ttf", "otf", "txt")

/**
 * Code copied from a website or an AI answer can carry a hidden payload or a
 * foreign licence. These marks stop the build so a person can read the block.
 */
val copiedCodeMarks = listOf(
    "stackoverflow.com", "stackexchange.com", "gist.github.com", "gist.githubusercontent.com",
    "chatgpt.com", "chat.openai.com", "openai.com", "copilot", "medium.com",
    "geeksforgeeks", "tutorialspoint", "javatpoint", "baeldung.com", "w3schools",
    "codegrepper", "pastebin.com", "stackabuse", "dev.to/",
    "copyright (c)", "copyright ©", "spdx-license-identifier", "licensed under the apache license",
    "licensed under the mit license", "licensed under the gnu"
)

/** A long run of base64 with no spaces usually hides a payload or a key. */
val base64Blob = Regex("[A-Za-z0-9+/]{200,}={0,2}")

/** A full IPv4 literal must never sit in screen code, so the TV address cannot show. */
val ipv4Literal = Regex("\\b(?:\\d{1,3}\\.){3}\\d{1,3}\\b")

val guardSource by tasks.registering {
    group = "verification"
    description = "Fails when the source holds hack code, a tracker host, or a foreign file."
    val source = fileTree("src")
    inputs.files(source)
    doLast {
        val problems = mutableListOf<String>()
        var scanned = 0
        source.forEach { file ->
            if (!file.isFile) return@forEach
            scanned++
            val extension = file.extension.lowercase()
            if (extension !in allowedSourceExtensions) {
                problems += "foreign file type .$extension: ${file.path}"
                return@forEach
            }
            if (extension !in setOf("kt", "xml", "txt")) return@forEach
            val text = file.readText()
            bannedCode.forEach { token ->
                if (text.contains(token)) problems += "hack code '$token' in ${file.path}"
            }
            bannedHosts.forEach { host ->
                if (text.contains(host, ignoreCase = true)) problems += "tracker host '$host' in ${file.path}"
            }
            copiedCodeMarks.forEach { mark ->
                if (text.contains(mark, ignoreCase = true)) problems += "copied code mark '$mark' in ${file.path}"
            }
            if (extension == "kt" && base64Blob.containsMatchIn(text)) {
                problems += "long base64 blob in ${file.path}"
            }
            Regex("https?://([A-Za-z0-9.-]+)").findAll(text).forEach { match ->
                val host = match.groupValues[1].lowercase()
                if ('$' !in host && host !in allowedHosts) problems += "unlisted host '$host' in ${file.path}"
            }
            if (file.path.replace('\\', '/').contains("/ui/") && ipv4Literal.containsMatchIn(text)) {
                problems += "device address on screen in ${file.path}"
            }
        }
        if (problems.isNotEmpty()) {
            throw GradleException("Security guard failed:\n" + problems.joinToString("\n") { "  - $it" })
        }
        logger.lifecycle("Security guard: $scanned source files are clean.")
    }
}

tasks.matching { it.name == "preBuild" }.configureEach { dependsOn(guardSource) }

val allowedApkEntry = Regex(
    "(AndroidManifest\\.xml|resources\\.arsc|DebugProbesKt\\.bin|kotlin-tooling-metadata\\.json|" +
        "classes[0-9]*\\.dex|assets/dexopt/baseline\\.profm?|" +
        "okhttp3/internal/publicsuffix/(publicsuffixes\\.gz|NOTICE)|" +
        "lib/(arm64-v8a|armeabi-v7a|x86|x86_64)/libandroidx\\.graphics\\.path\\.so)"
)

val bannedDexTokens = listOf(
    "dalvik/system/DexClassLoader", "dalvik/system/InMemoryDexClassLoader",
    "dalvik/system/PathClassLoader", "java/lang/Runtime;->exec", "java/lang/ProcessBuilder",
    "Landroid/webkit/WebView", "workers.dev", "cloudflare", "ngrok", "pastebin", "webhook",
    "appsflyer", "amplitude", "mixpanel", "onesignal", "crashlytics",
    "stackoverflow", "gist.github", "chatgpt", "openai.com"
)

fun guardApkTask(taskName: String, buildType: String) = tasks.register(taskName) {
    group = "verification"
    description = "Fails when a $buildType APK holds an unknown entry or a tracker host."
    val apkRoot = layout.buildDirectory.dir("outputs/apk")
    doLast {
        // Read the APK for this build type.
        val apks = apkRoot.get().asFile.walkTopDown()
            .filter { it.isFile && it.extension == "apk" && it.parentFile?.name == buildType }
            .sortedBy { it.path }
            .toList()
        if (apks.isEmpty()) throw GradleException("Security guard: no $buildType APK to check in ${apkRoot.get().asFile}")
        apks.forEach { apk ->
            val problems = mutableListOf<String>()
            var dexChecked = 0
            ZipFile(apk).use { zip ->
                zip.entries().asSequence().forEach { entry ->
                    val name = entry.name
                    val known = name.startsWith("res/") || name.startsWith("META-INF/") ||
                        name.startsWith("kotlin/") || allowedApkEntry.matches(name)
                    if (!known) problems += "unknown APK entry: $name"
                    if (entry.name.matches(Regex("classes[0-9]*\\.dex"))) {
                        dexChecked++
                        val text = zip.getInputStream(entry).readBytes().toString(Charsets.ISO_8859_1)
                        bannedDexTokens.forEach { token ->
                            if (text.contains(token)) problems += "hack code '$token' in ${entry.name}"
                        }
                    }
                }
            }
            if (problems.isNotEmpty()) {
                throw GradleException("Security guard failed for ${apk.name}:\n" + problems.joinToString("\n") { "  - $it" })
            }
            logger.lifecycle("Security guard: ${apk.name} is clean ($dexChecked dex files).")
        }
    }
}

val guardApkRelease = guardApkTask("guardApkRelease", "release")
val guardApkDebug = guardApkTask("guardApkDebug", "debug")

tasks.matching { it.name == "assembleRelease" }.configureEach { finalizedBy(guardApkRelease) }
tasks.matching { it.name == "assembleDebug" }.configureEach { finalizedBy(guardApkDebug) }

tasks.register("writeReleaseDependencyInventory") {
    val output = layout.buildDirectory.file("reports/security/release-dependencies.txt")
    outputs.file(output)
    outputs.upToDateWhen { false }
    doLast {
        val modules = configurations.getByName("releaseRuntimeClasspath").incoming.resolutionResult.allComponents
            .map { it.id }
            .filterIsInstance<org.gradle.api.artifacts.component.ModuleComponentIdentifier>()
            .map { "${it.group}:${it.module}:${it.version}" }
            .distinct()
            .sorted()
        output.get().asFile.apply {
            parentFile.mkdirs()
            writeText(modules.joinToString("\n", postfix = "\n"))
        }
    }
}
