import java.security.KeyStore
import java.security.MessageDigest
import java.util.Properties
import org.gradle.api.tasks.Sync

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val testSecrets = Properties().apply {
    val secretsFile = rootProject.file("test-secrets.properties")
    if (secretsFile.isFile) secretsFile.inputStream().use(::load)
}
val playBuild = providers.gradleProperty("playBuild").orNull?.toBoolean() == true ||
    providers.gradleProperty("playFeasibility").orNull?.toBoolean() == true
val privacyPolicyUrl = providers.gradleProperty("privacyPolicyUrl").orNull
    ?: "https://github.com/EnJirad/Orqen-Harness/blob/main/PRIVACY.md"
val uploadStorePath = providers.environmentVariable("MH_UPLOAD_STORE_FILE").orNull
val uploadStorePassword = providers.environmentVariable("MH_UPLOAD_STORE_PASSWORD").orNull
val uploadKeyAlias = providers.environmentVariable("MH_UPLOAD_KEY_ALIAS").orNull
val uploadKeyPassword = providers.environmentVariable("MH_UPLOAD_KEY_PASSWORD").orNull
val hasUploadSigning = listOf(
    uploadStorePath,
    uploadStorePassword,
    uploadKeyAlias,
    uploadKeyPassword,
).all { !it.isNullOrBlank() }
// The ARM64 runtime bundles (core / claude / python / android / dsh / agy) are published on the
// upstream prototype release. ORQEN's own repo has no releases yet, so pointing here is what makes
// first-run setup work. Override with -PruntimeReleaseBaseUrl=<url> when publishing your own.
val runtimeReleaseBaseUrl = providers.gradleProperty("runtimeReleaseBaseUrl").orNull
    ?: "https://github.com/techjarves/Mobile-Harness/releases/download/runtime-2026.09.4"
val appUpdateManifestUrl =
    "https://github.com/EnJirad/Orqen-Harness/releases/latest/download/orqen-update.json"
// --- Pinned debug signing key -------------------------------------------------------------------
// The Owner requires that EVERY build — on the phone and on GitHub Actions — is signed with the one
// key committed at ci/debug.keystore, because only an APK with that certificate can install over the
// previous one. AGP's fallback is to generate a brand-new ~/.android/debug.keystore per machine, which
// produces a different signature ("App not installed"). So when we are on CI and the pinned key is
// missing, this build must fail loudly instead of quietly shipping an unsignable upgrade.
val ciDebugKeystore = rootProject.file("ci/debug.keystore")
val runningOnCi = listOf(System.getenv("CI"), System.getenv("GITHUB_ACTIONS"))
    .any { it.equals("true", ignoreCase = true) }
if (!ciDebugKeystore.isFile && runningOnCi) {
    throw GradleException(
        "ci/debug.keystore is missing. Refusing to build: without it Gradle would generate a new " +
            "debug key, and the resulting APK could not install over the existing ORQEN build. " +
            "Restore the committed key instead of rotating it.",
    )
}

val runtimeBundleDir = rootProject.layout.projectDirectory.dir("dist/runtime-bundles")
val generatedRuntimeAssets = layout.buildDirectory.dir("generated/runtime-assets")

val prepareBundledAgentAssets = tasks.register<Sync>("prepareBundledAgentAssets") {
    from(runtimeBundleDir.file("pocketdev-agy-arm64-2026.09.1.tar.zst"))
    into(generatedRuntimeAssets.map { it.dir("shared/runtime") })
}

val prepareOfflineRuntimeAssets = tasks.register<Sync>("prepareOfflineRuntimeAssets") {
    from(
        runtimeBundleDir.file("pocketdev-core-arm64-2026.09.5.tar.zst"),
        runtimeBundleDir.file("pocketdev-claude-arm64-2026.11.1.tar.zst"),
        runtimeBundleDir.file("pocketdev-python-arm64-2026.09.2.tar.zst"),
        runtimeBundleDir.file("pocketdev-android-arm64-2026.09.1.tar.zst"),
        runtimeBundleDir.file("pocketdev-dsh-arm64-2026.09.1.tar.zst"),
    )
    into(generatedRuntimeAssets.map { it.dir("offline/runtime") })
}

fun buildConfigString(value: String): String =
    "\"${value.replace("\\", "\\\\").replace("\"", "\\\"")}\""

android {
    namespace = "com.jarves.mh"
    compileSdk = 36
    // NDK 28 emits flexible-page-size binaries for the static PRoot loader.
    // NDK 26 accepted the max-page-size flag but still produced 4 KiB LOAD
    // segments, which crash under 16 KiB Android runtimes. Builders may still
    // override this explicitly with -PmhNdkVersion=<version>.
    ndkVersion = providers.gradleProperty("mhNdkVersion").orNull ?: "28.2.13676358"

    signingConfigs {
        // Stable CI/debug signing key. Without this, every GitHub Actions run generates a fresh
        // debug keystore, so each APK has a different signature and cannot be installed over the
        // previous one ("App not installed"). This key is DEBUG ONLY: it is a public, non-secret
        // key that can never be used for a Play release.
        val ciDebugStore = ciDebugKeystore
        if (ciDebugStore.isFile) {
            create("ciDebug") {
                storeFile = ciDebugStore
                storePassword = providers.environmentVariable("MH_CI_DEBUG_STORE_PASSWORD").orNull
                    ?: "orqen-debug"
                keyAlias = providers.environmentVariable("MH_CI_DEBUG_KEY_ALIAS").orNull
                    ?: "orqen-debug"
                keyPassword = providers.environmentVariable("MH_CI_DEBUG_KEY_PASSWORD").orNull
                    ?: "orqen-debug"
                enableV1Signing = true
                enableV2Signing = true
            }
        }
        if (hasUploadSigning) {
            create("upload") {
                storeFile = rootProject.file(checkNotNull(uploadStorePath))
                storePassword = checkNotNull(uploadStorePassword)
                keyAlias = checkNotNull(uploadKeyAlias)
                keyPassword = checkNotNull(uploadKeyPassword)
                // AGP drops the legacy JAR signature for minSdk >= 24, but some
                // OEM installers (vivo) reject APKs without it as "missing the
                // developer certificate". Keep both; the key is unchanged.
                enableV1Signing = true
                enableV2Signing = true
            }
        }
    }

    defaultConfig {
        applicationId = "com.orqen.app"
        minSdk = 28
        // The direct APK retains the proven target-28 PRoot execution path. The
        // Play build targets current Android while its runtime path is validated.
        targetSdk = if (playBuild) 36 else 28
        // Keep literal defaults so F-Droid's static manifest parser can detect
        // the tagged release. Gradle properties may still override Play builds.
        // 1.0.12 fixed the cold-start crash in 1.0.11: MainViewModel's init collectors read two
        // fields declared further down the class, so they were still null during construction and
        // every launch died with a NullPointerException before the first frame.
        // 1.0.13 gives every agent the same engine: native provider tool calling, one turn/timeout
        // policy for CLI and API lanes alike, and a per-agent session identity.
        versionCode = 14
        versionName = "1.0.13"
        providers.gradleProperty("appVersionCode").orNull?.toIntOrNull()?.let { versionCode = it }
        providers.gradleProperty("appVersionName").orNull?.let { versionName = it }

        ndk.abiFilters += "arm64-v8a"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables.useSupportLibrary = true

        buildConfigField("boolean", "IS_PLAY_BUILD", playBuild.toString())
        buildConfigField("String", "PRIVACY_POLICY_URL", buildConfigString(privacyPolicyUrl))

        buildConfigField(
            "String",
            "TEST_OPENROUTER_API_KEY",
            "\"\"",
        )
    }

    flavorDimensions += "runtimeDelivery"
    productFlavors {
        create("online") {
            dimension = "runtimeDelivery"
            buildConfigField("boolean", "OFFLINE_RUNTIME_BUNDLES", "false")
            buildConfigField("String", "RUNTIME_RELEASE_BASE_URL", buildConfigString(runtimeReleaseBaseUrl))
            buildConfigField("String", "APP_UPDATE_MANIFEST_URL", buildConfigString(appUpdateManifestUrl))
            buildConfigField("String", "APP_VARIANT", "\"online\"")
        }
        create("offline") {
            dimension = "runtimeDelivery"
            buildConfigField("boolean", "OFFLINE_RUNTIME_BUNDLES", "true")
            buildConfigField("String", "RUNTIME_RELEASE_BASE_URL", buildConfigString(runtimeReleaseBaseUrl))
            buildConfigField("String", "APP_UPDATE_MANIFEST_URL", buildConfigString(appUpdateManifestUrl))
            buildConfigField("String", "APP_VARIANT", "\"offline\"")
        }
    }

    sourceSets.getByName("offline").assets.srcDir(generatedRuntimeAssets.map { it.dir("offline") })
    sourceSets.getByName("main").assets.srcDir(generatedRuntimeAssets.map { it.dir("shared") })

    buildTypes {
        debug {
            // Same signature on every build so repeated CI APKs install over each other.
            if (ciDebugKeystore.isFile) {
                signingConfig = signingConfigs.getByName("ciDebug")
            }
            buildConfigField(
                "String",
                "TEST_OPENROUTER_API_KEY",
                buildConfigString(testSecrets.getProperty("openrouter.apiKey", "")),
            )
        }
        release {
            isMinifyEnabled = false
            if (hasUploadSigning) {
                signingConfig = signingConfigs.getByName("upload")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // kotlinOptions.jvmTarget = "17"
    buildFeatures {
        compose = true
        buildConfig = true
    }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    packaging.resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    packaging.jniLibs.useLegacyPackaging = true
    androidResources.noCompress += "zst"

    testOptions {
        // Robolectric needs the merged resources/manifest to boot a real Android runtime on the JVM.
        unitTests.isIncludeAndroidResources = true
    }
}

// Defence in depth: AGP accepts whatever file sits at ci/debug.keystore. This check proves it is
// still the SAME certificate the phone already trusts (same SHA-256), so a well-meaning "refresh"
// of the keystore cannot silently break in-place updates. It runs as part of signing validation.
// The classes are imported at the top of this file on purpose: at script scope `java` resolves to
// Gradle's Java plugin extension, which shadows the `java.security` package.
// Kept in sync with `CiDebugKey.CERT_SHA256` by `CiDebugKeyTest`.
val pinnedSigningSha256 =
    "F5:06:E2:13:14:5A:52:D3:21:DC:89:CC:9B:FD:C0:2C:6A:7B:99:F8:A3:BA:37:E2:DC:4A:97:A6:DE:B2:6C:7C"
tasks.matching { it.name == "validateSigningCiDebug" }.configureEach {
    doFirst {
        val actual = runCatching {
            val store = KeyStore.getInstance(ciDebugKeystore, "orqen-debug".toCharArray())
            val cert = store.getCertificate("orqen-debug")
                ?: throw GradleException("ci/debug.keystore has no 'orqen-debug' alias")
            MessageDigest.getInstance("SHA-256")
                .digest(cert.encoded)
                .joinToString(":") { "%02X".format(it) }
        }.getOrElse { throw GradleException("Cannot read ci/debug.keystore: ${it.message}", it) }
        if (actual != pinnedSigningSha256) {
            throw GradleException(
                "ci/debug.keystore certificate changed.\n  expected SHA-256: $pinnedSigningSha256\n" +
                    "  actual   SHA-256: $actual\n" +
                    "Every ORQEN build must keep the original signing key or installed copies " +
                    "will refuse the update. Restore the committed key with `git checkout -- ci/debug.keystore`.",
            )
        }
    }
}

tasks.matching { it.name.startsWith("mergeOffline") && it.name.endsWith("Assets") }
    .configureEach { dependsOn(prepareOfflineRuntimeAssets) }

tasks.matching { it.name.startsWith("merge") && it.name.endsWith("Assets") }
    .configureEach { dependsOn(prepareBundledAgentAssets) }

tasks.matching { it.name.contains("lint", ignoreCase = true) }
    .configureEach { dependsOn(prepareBundledAgentAssets) }

tasks.matching { it.name.contains("Offline") && it.name.contains("lint", ignoreCase = true) }
    .configureEach { dependsOn(prepareOfflineRuntimeAssets) }

tasks.register("playReadinessCheck") {
    group = "verification"
    description = "Checks configuration required before uploading an ORQEN Play bundle."
    doLast {
        check(playBuild) { "Run with -PplayBuild=true." }
        check(privacyPolicyUrl.startsWith("https://")) {
            "privacyPolicyUrl must be a public HTTPS URL."
        }
        check(hasUploadSigning) {
            "Set ORQEN_UPLOAD_STORE_FILE (or MH_UPLOAD_STORE_FILE), STORE_PASSWORD, KEY_ALIAS, and KEY_PASSWORD."
        }
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.02.00"))
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.apache.commons:commons-compress:1.27.1")
    // SKILL.md front matter (name/description) is YAML. Parsing it with a real parser keeps
    // installed skills from GitHub / skills.sh usable without hand-rolled quote-and-colon cases.
    implementation("org.yaml:snakeyaml:2.4")
    implementation("com.github.luben:zstd-jni:1.5.7-12@aar")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250107")
    // Boots the real Android framework on the JVM so startup paths (Application/Activity/ViewModel
    // construction) can be proven instead of guessed. CI runs this as part of the unit-test gate.
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.test:core:1.6.1")
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
