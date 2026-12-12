/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

import java.util.Properties

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
}

// Release signing is configured only when keystore.properties exists. Every
// release MUST be signed with the same key for in-place self-update to work, so
// guard these files carefully. The canonical home is ~/.immortal-signing/ —
// OUTSIDE the repo, so no git clean/restore/checkout can ever delete it. A copy
// at the repo root (git-ignored) still works and takes precedence if present.
// storeFile is resolved relative to whichever keystore.properties was found.
val keystorePropsFile =
    rootProject.file("keystore.properties").takeIf { it.exists() }
        ?: File(System.getProperty("user.home"), ".immortal-signing/keystore.properties")
val keystoreProps =
    Properties().apply { if (keystorePropsFile.exists()) keystorePropsFile.inputStream().use(::load) }

// OAuth client ("TVs and Limited Input devices") for the YouTube music sign-in. Values come from
// the git-ignored local.properties keys yt.oauth.clientId / yt.oauth.clientSecret and are never
// committed (the repo is public). Absent keys compile to "" and the app reports sign-in as
// not set up. Control characters are dropped and quotes escaped so a value can't break Java.
val localProps =
    Properties().apply {
      rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use(::load)
    }
fun localJavaString(key: String): String {
  val raw = localProps.getProperty(key).orEmpty().trim().filterNot { it.isISOControl() }
  return "\"" + raw.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}

// Scratch diagnostics only: StrictMode must never reach a shipped or measured variant.
val strictModeRequested = providers.gradleProperty("portalStrictMode").orNull == "true"
if (strictModeRequested && gradle.startParameter.taskNames.any { task ->
      listOf("Release", "Performance", "Benchmark", "Dev").any { task.contains(it, ignoreCase = true) }
    }) {
  throw GradleException("-PportalStrictMode=true is for scratch debug builds only")
}

android {
  namespace = "com.immortal.launcher"
  compileSdk { version = release(36) { minorApiLevel = 1 } }

  defaultConfig {
    applicationId = "com.immortal.launcher"
    minSdk = 24
    targetSdk = 36
    versionCode = 360
    versionName = "1.367"
    // AGP rewrites the test manifest's instrumentation name from this setting.
    // The opt-in runner uses framework APIs against optimized targets; app builds are unchanged.
    testInstrumentationRunner =
        if (providers.gradleProperty("portalPlatformInstallerFixture").orNull == "true")
            "com.immortal.launcher.PlatformInstallerInstrumentation"
        else "com.immortal.launcher.PortalUxInstrumentation"

    // Controlled A/B candidate; normal builds keep WebView preparation dormant.
    buildConfigField("boolean", "PORTAL_WEBVIEW_BACKGROUND_STARTUP",
        (providers.gradleProperty("portalWebViewBackgroundStartup").orNull == "true").toString())

    // Opt-in Family-only compilation experiment, pinned to one APK; other installs allow rollback.
    val selfProfileEnabled = providers.gradleProperty("portalSelfInstallDexMetadata").orNull == "true"
    val selfProfileTarget = if (selfProfileEnabled)
        providers.gradleProperty("portalSelfInstallDexMetadataApkSha256").orNull.orEmpty() else ""
    if (selfProfileEnabled && !selfProfileTarget.matches(Regex("[a-f0-9]{64}"))) {
      throw GradleException("The self-install profile experiment requires a lowercase SHA-256 APK target")
    }
    buildConfigField("boolean", "PORTAL_SELF_INSTALL_DEX_METADATA", selfProfileEnabled.toString())
    buildConfigField("String", "PORTAL_SELF_INSTALL_DEX_METADATA_APK_SHA256", "\"$selfProfileTarget\"")

    // Filmstrip passed Family Area timing/compatibility gates; false keeps the legacy escape hatch.
    buildConfigField("boolean", "PORTAL_NATIVE_FILMSTRIP",
        ((providers.gradleProperty("portalNativeFilmstrip").orNull ?: "true") == "true").toString())
    // Native Home has not met its timing gate and remains opt-in for controlled experiments.
    buildConfigField("boolean", "PORTAL_NATIVE_HOME_TABS",
        (providers.gradleProperty("portalNativeHomeTabs").orNull == "true").toString())

    // In-window surfaces: host owned full-screen screens (Control Center) as alpha layers over a
    // hidden-but-alive Home, so returning to Home is an alpha flip, not a surface teardown + re-render.
    // Defaults ON (Control Center return proven 45ms->1ms). Override with -PportalInwindowSurfaces=false to disable.
    buildConfigField("boolean", "PORTAL_INWINDOW_SURFACES",
        ((providers.gradleProperty("portalInwindowSurfaces").orNull ?: "true") == "true").toString())

    // Official YouTube music sign-in (see localJavaString above); "" = not configured.
    buildConfigField("String", "YT_OAUTH_CLIENT_ID", localJavaString("yt.oauth.clientId"))
    buildConfigField("String", "YT_OAUTH_CLIENT_SECRET", localJavaString("yt.oauth.clientSecret"))

    // Production-grade "Hey Jarvis" wake engine (Picovoice Porcupine). AccessKey is injected from the
    // git-ignored local.properties key picovoice.accessKey (same path as the YouTube secret above);
    // never committed, and an absent key compiles to "" which keeps the engine inert (PorcupineWakeConfig).
    buildConfigField("String", "PICOVOICE_ACCESS_KEY", localJavaString("picovoice.accessKey"))
    // Master switch for the Porcupine engine. Defaults OFF: even with a key present the bundled
    // microWakeWord detector stays in charge until -PportalPicovoiceWake=true flips this on.
    buildConfigField("boolean", "PICOVOICE_WAKE_ENABLED",
        (providers.gradleProperty("portalPicovoiceWake").orNull == "true").toString())

    // Master switch for the FREE, fully-offline openWakeWord "hey jarvis" engine (OpenWakeWordWake).
    // No key needed — three bundled ONNX models run on-device. Defaults OFF: the bundled microWakeWord
    // detector stays in charge until -PportalOwwWake=true flips this on (OpenWakeWordWakeConfig).
    buildConfigField("boolean", "OWW_WAKE_ENABLED",
        (providers.gradleProperty("portalOwwWake").orNull == "true").toString())

    // Opens "Teach Jarvis your voice" without the face-recognition owner gate, for recording training
    // audio on a Portal where face enrolment isn't set up. Defaults OFF so production keeps the gate
    // (WakeCaptureAccess). Flip on only for an owner's own recording build: -PportalWakeCaptureOpen=true.
    buildConfigField("boolean", "WAKE_CAPTURE_OPEN",
        (providers.gradleProperty("portalWakeCaptureOpen").orNull == "true").toString())

    // Fixed-control functional probes stay dormant in production variants.
    buildConfigField("boolean", "PORTAL_HOME_UI_DIAGNOSTICS", "false")
    buildConfigField("boolean", "PORTAL_SETTINGS_UI_DIAGNOSTICS", "false")
    buildConfigField("boolean", "PORTAL_SETTINGS_PANE_DIAGNOSTICS", "false")
    // Generated screensaver scenes for verification captures (never a household's photos).
    // Release and dev builds cannot enable it; see ScreensaverTestSource.
    buildConfigField("boolean", "PORTAL_SCREENSAVER_TEST_SOURCE", "false")
    // Main-thread StrictMode diagnostics (penaltyLog only). Off everywhere; only the debug build
    // type reads -PportalStrictMode=true (see StrictModeDiagnostics and the guard below).
    buildConfigField("boolean", "PORTAL_STRICT_MODE_DIAGNOSTICS", "false")
    // Calling perf probe: an in-process two-peer loopback call (camera → HW encode → LAN →
    // decode → render) behind a Calls app button. Off in every normal build; measurement only.
    buildConfigField("boolean", "PORTAL_CALL_LOOPBACK",
        (providers.gradleProperty("portalCallLoopback").orNull == "true").toString())


    // Portal hardware is ARM only (gen-1/gen-2 Snapdragon, Portal TV Amlogic).
    // Kept as a guard so any future native dependency can't drag x86/x86_64 .so
    // files no Portal can run into the APK.
    ndk {
      abiFilters += listOf("arm64-v8a", "armeabi-v7a")
    }
  }

  signingConfigs {
    if (keystorePropsFile.exists()) {
      create("release") {
        storeFile = File(keystorePropsFile.parentFile, keystoreProps.getProperty("storeFile"))
        storePassword = keystoreProps.getProperty("storePassword")
        keyAlias = keystoreProps.getProperty("keyAlias")
        keyPassword = keystoreProps.getProperty("keyPassword")
      }
    }
  }

  buildTypes {
    release {
      isMinifyEnabled = false
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      if (keystorePropsFile.exists()) {
        signingConfig = signingConfigs.getByName("release")
      } else if (gradle.startParameter.taskNames.any { it.contains("Release", ignoreCase = true) }) {
        // Every Immortal release MUST be signed with the same key for in-place
        // self-update to work. Without keystore.properties the release would be
        // unsigned (or debug-signed), which SILENTLY breaks self-update on devices
        // (signature mismatch). Fail loudly instead of shipping a mis-signed build.
        throw GradleException(
            "Release build requires signing but no keystore.properties was found " +
                "(looked at ${keystorePropsFile.path}). Provide it (see the signing " +
                "comment above) or build a debug variant — refusing to produce an " +
                "unsigned/mis-signed release.")
      }
    }
    debug {
      // Lets a debug build install alongside a provisioned release for testing.
      applicationIdSuffix = ".debug"
      // JVM unit-test coverage on demand (`-PjacocoReport=true`): instruments debug classes for
      // testDebugUnitTest and enables createDebugUnitTestCoverageReport (HTML + XML under
      // build/reports/coverage/test/debug). Off for normal builds, so they stay uninstrumented.
      enableUnitTestCoverage = providers.gradleProperty("jacocoReport").orNull == "true"
      buildConfigField("boolean", "PORTAL_SCREENSAVER_TEST_SOURCE", "true")
      buildConfigField("boolean", "PORTAL_STRICT_MODE_DIAGNOSTICS", strictModeRequested.toString())
    }
    // Family iteration uses the accepted native R8 rules with ordinary production
    // feature gates. Debug fixtures and benchmark-only UI observers stay excluded.
    create("performance") {
      initWith(getByName("release"))
      applicationIdSuffix = ".debug"
      isDebuggable = false
      isMinifyEnabled = true
      signingConfig = signingConfigs.getByName("debug")
      matchingFallbacks += "release"
      proguardFiles("portal-r8-rules.pro", "benchmark-r8-native-rules.pro")
      // Verification captures on family devices must use generated scenes (fleet action).
      buildConfigField("boolean", "PORTAL_SCREENSAVER_TEST_SOURCE", "true")
    }
    // Measure without replacing a provisioned release or losing the debug device's
    // configuration. Native R8 is the accepted Family Area benchmark default;
    // explicit portalBenchmarkNativeR8=false retains the unoptimized control.
    create("benchmark") {
      initWith(getByName("release"))
      // Benchmark-only test access; Fleet auth, Dev Mode, Window and collector guards remain.
      buildConfigField("boolean", "PORTAL_HOME_UI_DIAGNOSTICS", "true")
      buildConfigField("boolean", "PORTAL_SCREENSAVER_TEST_SOURCE", "true")
      // Functional observation has separate opt-in; never use it for timing comparisons.
      buildConfigField("boolean", "PORTAL_SETTINGS_UI_DIAGNOSTICS",
          (providers.gradleProperty("portalSettingsUiDiagnostics").orNull == "true").toString())
      // Work attribution only; disabled for ordinary and final speed-comparison builds.
      buildConfigField("boolean", "PORTAL_SETTINGS_PANE_DIAGNOSTICS",
          (providers.gradleProperty("portalSettingsPaneDiagnostics").orNull == "true").toString())
      applicationIdSuffix = ".debug"
      isDebuggable = false
      signingConfig = signingConfigs.getByName("debug")
      matchingFallbacks += "release"
      // Preserve the older external-probe compatibility mode when explicitly requested.
      val compatibilityR8 = providers.gradleProperty("portalBenchmarkOptimize").orNull == "true"
      val nativeR8 = providers.gradleProperty("portalBenchmarkNativeR8").orNull
          ?.let { it == "true" } ?: !compatibilityR8
      if (nativeR8 || compatibilityR8) {
        isMinifyEnabled = true
        if (nativeR8) {
          proguardFiles("portal-r8-rules.pro", "benchmark-r8-native-rules.pro")
        } else {
          proguardFiles("benchmark-rules.pro")
        }
      }
    }
    // Release-faithful iteration build. Same applicationId + same signing key + minify off
    // (inherited from release via initWith), so it provisions identically — home role, device
    // admin, and self-update signature checks all behave exactly as on a release build. The ONLY
    // difference is `debuggable = true`, which lets `adb install -r -d` freely replace or downgrade
    // it. That sidesteps the two walls a pure release build hits on a dev device: version-code
    // downgrades (a feature branch is always a lower code) and the device admin blocking uninstall.
    // Use for on-device iteration; validate the true `release` artifact before shipping.
    create("dev") {
      initWith(getByName("release"))
      isDebuggable = true
      matchingFallbacks += "release"
    }
  }
  packaging {
    jniLibs {
      // WebRTC is ~6.5 MB per 32-bit ABI. Calling needs a 64-bit Portal; a 32-bit process reports
      // calling as unavailable instead of crashing (CallMedia.available()).
      excludes += "lib/armeabi-v7a/libjingle_peerconnection_so.so"
      // Who's there? runs on 64-bit Portals only; a 32-bit process reports recognition as
      // unavailable (FaceModels.load catches the missing library) instead of crashing.
      excludes += "lib/armeabi-v7a/libtensorflowlite_jni.so"
    }
  }
  // Face models are memory-mapped straight from the APK, so they must stay uncompressed.
  androidResources {
    noCompress += "tflite"
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }
  buildFeatures {
    compose = true
    buildConfig = true
  }
}

dependencies {
  implementation("com.squareup.okhttp3:okhttp:4.12.0")
  implementation(platform(libs.androidx.compose.bom))
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.exifinterface)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  // Stable background-only startup API; minSdk 24, with supported legacy-provider fallback.
  implementation("androidx.webkit:webkit:1.17.1")
  // Baseline-profile install for OTA/sideloaded builds, run by BackgroundProfileInstall (not androidx Startup).
  implementation("androidx.profileinstaller:profileinstaller:1.4.0")
  // Smooth drag-to-reorder + animated reflow for the home-screen app grid (Apache-2.0).
  implementation(libs.reorderable)
  debugImplementation(libs.androidx.compose.ui.tooling)

  // SMB/CIFS client for the "network share" screensaver source (smbj — SMB 2/3, incl. 3.1.1).
  // minify is off, so no R8 keep rules are needed. slf4j-nop silences its logging facade.
  implementation("com.hierynomus:smbj:0.13.0")
  runtimeOnly("org.slf4j:slf4j-nop:1.7.36")

  // QR encoder for the "Set up from your phone" screen (scan the LAN address). Core only — we
  // render the BitMatrix to a Bitmap ourselves, no Android-specific zxing module needed.
  implementation("com.google.zxing:core:3.5.3")

  // ML Kit face detection (bundled model — no Play Services on a provisioned Portal).
  // Feeds FaceFocusStore: one small decode per photo, cached focal points so screensaver
  // crops/pans keep faces in frame ("fast" mode, boxes only — no landmarks/classification).
  implementation("com.google.mlkit:face-detection:16.1.7")

  // Media3 Transformer: on-device, hardware-accelerated video downscale/transcode for the
  // screensaver media cache ([VideoTranscoder]) — turns near-original remote clips into
  // 1200x800 derivatives the Portal stores and replays locally. -effect provides Presentation
  // (aspect-fit resize); -common carries MediaItem etc.
  implementation("androidx.media3:media3-transformer:1.5.1")
  implementation("androidx.media3:media3-effect:1.5.1")
  implementation("androidx.media3:media3-common:1.5.1")
  // Live camera video in the Control Center: HA's `camera/stream` HLS, played by the ExoPlayer that
  // Transformer already brings in (this adds only the HLS extractor/playlist module).
  implementation("androidx.media3:media3-exoplayer:1.5.1")
  implementation("androidx.media3:media3-exoplayer-hls:1.5.1")

  // Hearthpane Calling: Google's libwebrtc, prebuilt (Apache-2.0, no GMS). Camera2 capture, HW
  // H.264/VP8 via MediaCodec, software AEC3/NS/AGC, DTLS-SRTP. Only the arm64-v8a .so ships (see
  // packaging below): every calling-capable Portal runs a 64-bit process.
  implementation("io.getstream:stream-webrtc-android:1.3.10")

  // Who's there?: on-device face detection (MediaPipe BlazeFace) + embedding (OpenCV Zoo SFace),
  // both bundled TFLite models under Apache-2.0 (assets/whos_there/NOTICES.txt). Plain TFLite
  // runtime (Apache-2.0, no Play services): 3.4 MB arm64 vs 17.6 MB for ONNX Runtime.
  implementation("org.tensorflow:tensorflow-lite:2.16.1")

  // Production-grade "Hey Jarvis" wake engine (Picovoice Porcupine, built-in JARVIS keyword) —
  // replaces the custom microWakeWord tflite detector once an AccessKey is provided; inert without
  // one (PorcupineWake / PorcupineWakeConfig; see scratch-tmp/porcupine-integration-plan.md).
  // Apache-2.0 binding. Native .so ships arm64-v8a + armeabi-v7a among others; the project
  // abiFilters already restrict the APK to those two Portal ABIs, so x86 libs are dropped.
  implementation("ai.picovoice:porcupine-android:3.0.3")

  // FREE, fully-offline "Hey Jarvis" wake engine: openWakeWord's pre-trained 3-stage ONNX pipeline
  // (OpenWakeWordWake / OpenWakeWordWakeConfig; see scratch-tmp/oww-integration-plan.md). ONNX Runtime
  // is the runtime every proven openWakeWord Android port uses and the only one whose melspectrogram
  // model is self-contained (the tflite variant needs TF-Select/Flex STFT ops this app's plain TFLite
  // runtime lacks). Apache-2.0 runtime; the CC BY-NC-SA 4.0 model weights are bundled under
  // assets/wake/openwakeword/ (see that dir's NOTICE.md). arm64-v8a/armeabi-v7a .so only (abiFilters).
  // Inert unless -PportalOwwWake=true; no key, no network.
  implementation("com.microsoft.onnxruntime:onnxruntime-android:1.20.0")

  // Unit tests (pure JVM — no device/emulator). org.json provides a real
  // implementation so JSON-parsing logic can be tested off-device (the android.jar
  // stub used in unit tests otherwise throws "not mocked").
  testImplementation(libs.junit)
  testImplementation("org.json:json:20240303")
  // Pure-JVM mock of Context so the registry's apply/onApplied path is unit-testable without
  // Robolectric (no instrumented android-all for compileSdk 36 / AGP 9 yet). The Context is only
  // passed through to setters, so a mock that's never dereferenced is enough.
  testImplementation("org.mockito:mockito-core:5.11.0")
}

// Compose stability/skippability reports on demand (`-PcomposeReports=true`): writes
// build/compose-reports/*-classes.txt and *-composables.txt. Off for normal builds.
if (providers.gradleProperty("composeReports").orNull == "true") {
  composeCompiler {
    reportsDestination.set(layout.buildDirectory.dir("compose-reports"))
    metricsDestination.set(layout.buildDirectory.dir("compose-reports"))
  }
}
