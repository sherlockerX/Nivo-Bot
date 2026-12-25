import java.util.Properties

plugins {
    id("com.android.application")
    // nanoMuse: no org.jetbrains.kotlin.android: AGP 9 compiles Kotlin itself (built-in Kotlin).
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.devtools.ksp")
}

// Build-time customization values that must NOT ship in the public
// open-source mirror. `provider-customization.properties` is tracked in the PRIVATE
// MinisApp repo (with real values) and listed under `private:` in
// PUBLISH_MANIFEST.yml so it is never synced; the public repo ships only
// `provider-customization.properties.example` (empty values). A build without a
// configured value compiles fine but fails at runtime the first time the
// value is required (see ClaudeOAuthManager). See docs/PUBLISH_POLICY.md.
val appCustomization = Properties().apply {
    val f = rootProject.file("app/provider-customization.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun customizationValue(key: String): String =
    (appCustomization.getProperty(key) ?: "").replace("\"", "\\\"")

android {
    namespace = "com.openminis.app"
    // [T-android-dynamic-island] Bumped 35→36 so the Android 16 (Baklava)
    // Live Updates APIs — Notification.ProgressStyle, FLAG_PROMOTED_ONGOING,
    // NotificationManager.canPostPromotedNotifications(), setShortCriticalText —
    // are available to compile against. targetSdk stays 35 to avoid pulling in
    // Android 16 behavior changes; the Live Updates path is runtime-gated on
    // Build.VERSION.SDK_INT >= 36 (see DynamicIslandSupport / AgentForegroundService).
    // nanoMuse: 37.1, which Compose 1.13 (BOM 2026.11.01) compiles against; targetSdk stays 35.
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }
    // nanoMuse: pin the NDK this repository is built and released with (r27c);
    // deps/build_proot.sh uses the same one through ANDROID_NDK_HOME.
    ndkVersion = "27.2.12479018"

    // nanoMuse: release builds are signed with the project key when
    // android/keystore.properties exists (storeFile / storePassword / keyAlias /
    // keyPassword; git-ignored) and fall back to the debug key otherwise, so a
    // release APK can be built by anyone. One key for every version.
    signingConfigs {
        val keystoreProperties = rootProject.file("../../keystore.properties")
        // nanoMuse：发行入口要求专用签名，避免误用本机Debug证书。
        check(project.findProperty("nm.requireReleaseKey") != "true" || keystoreProperties.isFile) {
            "Release signing requires android/keystore.properties"
        }
        // nanoMuse：正式签名与显式未签名模式互斥，避免CI产物含义不清。
        check(project.findProperty("nm.requireReleaseKey") != "true" || project.findProperty("nm.unsignedRelease") != "true") {
            "Release signing and unsigned release cannot be requested together"
        }
        if (keystoreProperties.isFile) {
            val props = Properties()
            keystoreProperties.inputStream().use { props.load(it) }
            create("nanomuse") {
                storeFile = file(props.getProperty("storeFile"))
                // nanoMuse：密码可由本机凭据临时注入，不必写进源码或properties文件。
                storePassword = System.getenv("NICHOLASX_STORE_PASSWORD") ?: props.getProperty("storePassword")
                keyAlias = props.getProperty("keyAlias")
                keyPassword = System.getenv("NICHOLASX_KEY_PASSWORD") ?: props.getProperty("keyPassword")
            }
        }
    }

    defaultConfig {
        applicationId = "io.github.nivo"
        minSdk = 26
        targetSdk = 35
        // nanoMuse：Nicholasx的Android独立发行版本，内部编号保持递增。
        versionCode = 82
        versionName = "2.1.16"

        // nanoMuse: 有些系统通知头只读取应用图标。构建时可指定它，桌面仍由各入口的别名控制。
        manifestPlaceholders["nmApplicationIcon"] = when (val icon = providers.gradleProperty("nm.applicationIcon").orNull) {
            null, "auto" -> "@mipmap/nm_nivo_application"
            "classic_light", "classic_dark", "gold", "sunset" -> "@mipmap/ic_launcher_$icon"
            else -> error("未知的应用图标款式：$icon")
        }

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // System prompt prefix required by Anthropic for Claude Code OAuth
        // credentials. Empty in the public mirror (see provider-customization.properties).
        buildConfigField(
            "String",
            "ANTHROPIC_OAUTH_IDENTIFIER_PROMPT",
            "\"${customizationValue("ANTHROPIC_OAUTH_IDENTIFIER_PROMPT")}\""
        )

        ndk {
            // nanoMuse: `-Pnm.abi=x86_64` builds a chat-only test APK for the x86_64 emulator
            // (the proot / rclone / VAD payloads are arm64-only, so the sandbox stays off there).
            abiFilters += listOf((project.findProperty("nm.abi") as String?) ?: "arm64-v8a")
        }

        externalNativeBuild {
            cmake {
                cppFlags += "-std=c++17"
                arguments += "-DANDROID_STL=c++_shared"
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    buildTypes {
        // nanoMuse: 隔离模拟器验收数据，正式包和现有安装均不受影响。
        debug {
            if (project.findProperty("nm.uiTest") == "true") applicationIdSuffix = ".uitest"
        }
        release {
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // nanoMuse：CI无正式证书时显式生成未签名包，本地默认签名行为保持兼容。
            signingConfig = if (project.findProperty("nm.unsignedRelease") == "true") null
                else signingConfigs.findByName("nanomuse") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // nanoMuse: no kotlinOptions under built-in Kotlin; the Kotlin jvmTarget follows
    // targetCompatibility above (17).

    buildFeatures {
        compose = true
        buildConfig = true
    }

    androidResources {
        noCompress += listOf("tar.gz", "proot-aarch64")
        // nanoMuse: a warm arm64 build leaves sandbox payloads in the shared assets directory.
        if (project.findProperty("nm.abi") == "x86_64") {
            // An explicit list replaces AGP's defaults, so retain its normal hidden-file filters.
            ignoreAssetsPatterns += "!.svn:!.git:!.ds_store:!*.scc:.*:<dir>_*:!CVS:!thumbs.db:!picasa.ini:!*~".split(":")
            ignoreAssetsPatterns += listOf("proot-aarch64", "alpine-minirootfs.tar.gz", "alpine-minirootfs.tar")
        }
    }

    // nanoMuse: was android:extractNativeLibs="true" in the manifest, which AGP 9 refuses; proot
    // and the other executables must sit unpacked in the native library directory.
    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    // [T-android-downgrade-compat] MigrationTestHelper loads the exported
    // schema JSON from the TEST APK's assets, not from the project directory —
    // without this it fails with "Cannot find the schema file in the assets
    // folder" no matter that the files exist on disk.
    sourceSets {
        getByName("androidTest") {
            assets.srcDirs("$projectDir/schemas")
        }
    }

    lint {
        // AGP 8.x ships a NonNullableMutableLiveData detector that throws
        // IncompatibleClassChangeError on Kotlin source during
        // lintVitalAnalyzeRelease, regardless of whether the project uses
        // LiveData (this project does not). The crash happens in the
        // detector's dispatch phase — before the configured `disable` list
        // is consulted — so disabling the rule alone is not enough.
        // checkReleaseBuilds=false skips lintVitalAnalyzeRelease entirely;
        // debug-build lint coverage is unaffected. Re-enable once AGP ships
        // a fixed detector (tracked at issuetracker.google.com/388538014).
        checkReleaseBuilds = false
        disable += "NonNullableMutableLiveData"
    }
}

// [T-android-downgrade-compat] Room needs an explicit output directory once
// `exportSchema = true`. The generated JSON is COMMITTED: it is what
// MigrationTestHelper replays to prove every upgrade — and every no-op
// downgrade — still produces the schema the entities expect. Without it the
// migration chain has no automated check and only a real device install can
// catch a break.
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
    // nanoMuse: Room 2.7+ writes Kotlin by default; keep the Java sources 2.6.1 generated.
    arg("room.generateKotlin", "false")
}

// [T-bash-on-demand] Keep the shared bashism rule table / test vectors as a
// SINGLE source of truth (src/shared/bashism) — copy into assets at build
// time instead of committing duplicate JSON. iOS references the same files as
// bundle resources. Runs before every asset merge so debug/release stay fresh.
val copyBashismRules by tasks.registering(Copy::class) {
    from(rootProject.file("../shared/bashism")) {
        include("bashism_rules.json", "bashism_test_vectors.json")
    }
    into(layout.projectDirectory.dir("src/main/assets/bashism"))
}
tasks.matching { it.name.startsWith("merge") && it.name.endsWith("Assets") }
    .configureEach { dependsOn(copyBashismRules) }
tasks.named("preBuild") { dependsOn(copyBashismRules) }

// [T-android-debugserver-skill] Stage the debug-server skill + an Android
// reference client into the DEBUG-ONLY asset source set, so the debug server
// can serve them over GET /skill (mirrors the iOS "Generate Debug Skill" build
// phase). Single source of truth stays .claude/skills/debug-server/.
//
// Wired to DEBUG asset merges only: src/debug/assets never reaches a release
// APK, so the tooling docs can't ship to users. `assets` is also declared as an
// output so Gradle re-runs this when the skill changes but skips it otherwise.
val stageDebugSkillAssets by tasks.registering(Exec::class) {
    val script = rootProject.file("../../scripts/gen_debug_skill_android.sh")
    val skillDir = rootProject.file("../../.claude/skills/debug-server")
    onlyIf { script.exists() }
    // Declare the inputs only when they exist. `.optional()` covers an unset
    // property, not a path that is absent: Gradle validates inputs before it
    // consults onlyIf, so a missing skill dir fails the build outright. The
    // public mirror has neither the script nor .claude/skills, and must still
    // build.
    if (skillDir.isDirectory) inputs.dir(skillDir)
    if (script.isFile) inputs.file(script)
    outputs.dir(layout.projectDirectory.dir("src/debug/assets/debug-skill"))
    // nanoMuse: Windows可显式选择Git Bash，避免系统WSL占位程序抢先匹配。
    commandLine(providers.gradleProperty("nm.bash").getOrElse("bash"), script.absolutePath)
}
tasks.matching { it.name.startsWith("merge") && it.name.endsWith("Assets") && it.name.contains("Debug") }
    .configureEach { dependsOn(stageDebugSkillAssets) }

dependencies {
    // Compose BOM
    // nanoMuse: 2026.11.01 brings Compose 1.13 and Material3 1.5.0 (Expressive without opt-in).
    val composeBom = platform("androidx.compose:compose-bom:2026.11.01")
    implementation(composeBom)
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    // nanoMuse: the frosted-glass pill bottom bar: Haze backdrop blur, in the Pixel taskbar's manner.
    // 2.x splits blur into haze-blur (Modifier.hazeBlur); 2.1.0 (2026-11-02), not 2.2.0
    // from the day of this change.
    implementation("dev.chrisbanes.haze:haze:2.1.0")
    implementation("dev.chrisbanes.haze:haze-blur:2.1.0")

    // nanoMuse: the camera on a video call (a JPEG frame a second to the real-time model).
    val cameraX = "1.4.2"
    implementation("androidx.camera:camera-core:$cameraX")
    implementation("androidx.camera:camera-camera2:$cameraX")
    implementation("androidx.camera:camera-lifecycle:$cameraX")
    implementation("androidx.camera:camera-view:$cameraX")

    // [T-android-tablet-split] Adaptive list-detail layout for tablets/large
    // windows. Version pinned explicitly rather than left to the BOM: the
    // 2025.09.00 BOM does not manage the material3.adaptive group at all, so
    // an unversioned coordinate fails to resolve.
    //
    // 1.2.0, not the newer 1.3.0: 1.3.0 hard-requires compileSdk 37 AND
    // Android Gradle Plugin 9.1.0, and this module is on compileSdk 36 /
    // AGP 8.7.3 — it fails at configuration time, not with a warning. Moving
    // either is a separate, much larger change. 1.2.0 is stable and carries
    // NavigableListDetailPaneScaffold, which is all this needs.
    // nanoMuse: the module is now on compileSdk 37.1 and AGP 9.5, so 1.3.0 (stable, 2026-08-12).
    //
    // The adaptive-navigation3 artifact is NOT used — still alpha, and would
    // require migrating off classic Navigation Compose.
    implementation("androidx.compose.material3:material3-window-size-class")
    implementation("androidx.compose.material3.adaptive:adaptive:1.3.0")
    implementation("androidx.compose.material3.adaptive:adaptive-layout:1.3.0")
    implementation("androidx.compose.material3.adaptive:adaptive-navigation:1.3.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")

    // Core
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    // ProcessLifecycleOwner — used by XAIOAuthManager to detect Custom
    // Tab dismissal (T-xai-oauth-stop-resume port iOS d1dbdd5d).
    implementation("androidx.lifecycle:lifecycle-process:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.exifinterface:exifinterface:1.3.7")

    // Navigation
    implementation("androidx.navigation:navigation-compose:2.8.5")

    // Room
    // nanoMuse: 2.8.5: Room supports KSP2 (the only KSP from 2.3 on) from 2.7.0.
    implementation("androidx.room:room-runtime:2.8.5")
    implementation("androidx.room:room-ktx:2.8.5")
    ksp("androidx.room:room-compiler:2.8.5")

    // DataStore
    implementation("androidx.datastore:datastore-preferences:1.1.1")

    // Security (EncryptedSharedPreferences)
    implementation("androidx.security:security-crypto:1.1.0-alpha06")

    // OkHttp
    // [T-android-vad] Silero v5 VAD (ONNX Runtime + WebRTC APM). The Android
    // build of the exact library iOS uses via SPM, from the same author, so
    // both platforms share one model and one set of thresholds. Carries
    // native .so payloads for ONNX Runtime and the APM — see the abiFilters
    // note in `ndk`; we ship arm64-v8a only.
    implementation("com.github.helloooideeeeea:RealTimeCutVADLibraryForAndroid:1.0.5@aar")

    // rclone, via its official gomobile binding, for backup destinations
    // (SMB / WebDAV / SFTP / S3 / FTP). Build it with
    // `deps/build_rclone_android.sh` — the .aar is a build artifact under
    // app/libs/, not a checked-in binary. Backends are decided by
    // deps/rclone-mobile/backends/backends.go, shared with the iOS build.
    // nanoMuse: 直接引用同一本地AAR，避免Lint把命名参数误当成Windows缓存路径。
    implementation(files("libs/rclone.aar"))

    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.okhttp3:okhttp-sse:4.12.0")

    // Kotlinx Serialization
    // nanoMuse: 1.8.1, the floor room-migration 2.8.5 is built against (MigrationTestHelper
    // threw AbstractMethodError on 1.7.3).
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")

    // Coil (image loading)
    implementation("io.coil-kt:coil-compose:2.7.0")

    // Markdown rendering (mikepenz multiplatform-markdown-renderer)
    implementation("com.mikepenz:multiplatform-markdown-renderer-android:0.33.0")
    implementation("com.mikepenz:multiplatform-markdown-renderer-m3-android:0.33.0")

    // Chrome Custom Tabs (in-app browser for OAuth)
    implementation("androidx.browser:browser:1.8.0")

    // T-pwa-1: WebViewAssetLoader serves pinned PWA HTML under
    // https://appassets.androidplatform.net/ inside PwaActivity, so
    // sibling CSS/JS resolve against the file's parent dir without
    // granting WebView raw file:// access.
    implementation("androidx.webkit:webkit:1.12.1")

    // Drag-to-reorder for LazyColumn
    implementation("sh.calvin.reorderable:reorderable:2.4.0")

    // Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // T283: ACRA — local crash report capture. acra-core only (no http
    // sender, no network permission). CrashFileSender writes reports to
    // filesDir/logs/ where LogManagementScreen surfaces them.
    implementation("ch.acra:acra-core:5.12.0")

    // T322: Shizuku SDK — offloads privileged Android system APIs (PackageManager,
    // PermissionManager, ActivityManager, AppOps, IInputManager, …) through a
    // user-installed Shizuku app running as adb shell (uid=2000) or root. The CLI
    // surface `android-shizuku-cli` is a NativeOffloadHandler that forwards argv into
    // these hidden APIs via Shizuku's binder. `api` provides the manager binder
    // proxy + permission flow, `provider` registers the in-process content
    // provider that hosts the user-app side of the binder.
    //
    // [T-android-privileged-backend] AXManager (Axeron) needs NO extra
    // dependency: its server is a drop-in Shizuku-protocol implementation that
    // `sendBinder`s into the standard `<applicationId>.shizuku` ShizukuProvider
    // (verified against the installed APK). AxeronBackend therefore rides the
    // same `rikka.shizuku.Shizuku` client + provider declared above. The
    // earlier Axeron-API SDK route was dropped — it duplicated the
    // `moe.shizuku.*` classes (AGP checkDuplicateClasses failure) and pulled an
    // incompatible androidx.core / minSdk for zero added capability.
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")

    // Testing — JVM unit tests
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("org.json:json:20231013")
    // nanoMuse: Exercise Android speech factories and dispatch in JVM regression tests.
    testImplementation("org.mockito:mockito-core:5.24.0")

    // Testing — Instrumented (on-device) tests
    // [T-android-downgrade-compat] MigrationTestHelper replays the committed
    // schema json to prove every migration — upgrade AND the no-op downgrade —
    // still lands on the schema the entities expect.
    androidTestImplementation("androidx.room:room-testing:2.8.5")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:rules:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    androidTestImplementation("junit:junit:4.13.2")
}
