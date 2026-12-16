// SPDX-License-Identifier: GPL-3.0-only
import java.util.Properties
import java.security.MessageDigest
import java.net.URI

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// ---- Release configuration (F-DIST-03): single source in release-config/channels.properties ----
val channels = Properties().apply { rootProject.file("release-config/channels.properties").inputStream().use { load(it) } }
val modelUrl = channels.getProperty("translationModelUrl", "")
require(modelUrl.isEmpty() || modelUrl.matches(
    Regex("https://github[.]com/DanielGong12138/GooseyArc/releases/download/[A-Za-z0-9_-][A-Za-z0-9._-]*/weights[.]gam")))
val allowLocalPackaging = (findProperty("gooseyarc.allowLocalPackaging") as String?) == "true"

// ---- E0-S full recovery test (UNIFIED_STORAGE §12.5): a SEPARATE test app (applicationId …storagetest) that only ever
// uses Download/GooseyArc/_Dev/_Test/<run>/. Set -Pgooseyarc.storageTestRun=<run>; normal builds leave it empty.
val storageTestRun = ((findProperty("gooseyarc.storageTestRun") as String?) ?: "").also {
    require(it.matches(Regex("[A-Za-z0-9_-]{0,40}"))) { "gooseyarc.storageTestRun: letters, digits, _ and - only" }
}

// ---- Test signing: independent key generated outside the repo (BUILDING.md). Never ~/.android/debug.keystore. ----
val signingProps = Properties().apply {
    val f = rootProject.file("release-config/local-signing.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

val feedbackLab = providers.gradleProperty("gooseyarc.feedbackLab").orNull == "true"
val includeFcDebug = providers.gradleProperty("gooseyarc.fc").orNull != "false"
val candidates = mapOf("mgba" to listOf("mgba"), "melonds" to listOf("melonds"), "dual" to listOf("mgba", "melonds"))
val productionCores = candidates.getValue("dual") + "fc"

// Separate local production-identity validation from binary distribution.
val localPlayCandidate = providers.gradleProperty("gooseyarc.localPlayCandidate").orNull == "true"
require(!localPlayCandidate || (channels.getProperty("play.status") == "pending" &&
    storageTestRun.isEmpty() && !allowLocalPackaging)) { "Local Play validation requires a pending channel" }
@Suppress("UNCHECKED_CAST")
val approvedPlayCoreIds = run {
    val registry = groovy.json.JsonSlurper().parse(rootProject.file("compliance/components.json")) as Map<String, Any?>
    val rows = registry["components"] as List<Map<String, Any?>>
    fun approved(component: String): Boolean {
        val c = rows.single { it["id"] == component }
        val audit = c["audit"] as? Map<*, *>
        val review = c["review"] as? Map<*, *>
        return c["scope"] == "shipped" && c["status"] == "APPROVED" && review?.get("publicRelease") == "APPROVED" &&
            (audit?.get("ownerConfirmed") as? String)?.isNotBlank() == true
    }
    productionCores.filter { id ->
        if (id == "fc") approved("core-binjnes") && approved("fc-adapter") else approved("core-$id")
    }
}

val playCoreIds = if (localPlayCandidate) productionCores else approvedPlayCoreIds

// The website alone has an installation check. Keep its sources out of the Play graph.
// The play.* identity fields predate dual delivery and are shared by both channels.
val webEnabled = channels.getProperty("web.status") == "enabled" && channels.getProperty("web.versionVerified") == "true"
val productionLinks = if (webEnabled && !localPlayCandidate) "web" else "play"

android {
    namespace = "xyz.goosegba.arc"
    compileSdk = libs.versions.compileSdk.get().toInt()
    ndkVersion = libs.versions.ndk.get()

    defaultConfig {
        applicationId = channels.getProperty("applicationId")
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = (property("gooseyarc.versionCode") as String).toInt()
        versionName = property("gooseyarc.versionName") as String
        testInstrumentationRunner = "xyz.goosegba.arc.GaTestRunner"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
        buildConfigField("String", "MODEL_URL", "\"$modelUrl\"")
        buildConfigField("String", "SOURCE_URL", "\"${channels.getProperty("sourceCodeUrl", "")}\"")
        buildConfigField("String", "SOURCE_INFO_URL", "\"${channels.getProperty("sourceInfoUrl", "")}\"")
        buildConfigField("String", "STORAGE_TEST_RUN", "\"$storageTestRun\"")
        // Development tools (MockCore launch, demo tools). Debug and the local "optimized" test build only; never release.
        buildConfigField("String", "CANDIDATE", "\"\"")
        buildConfigField("boolean", "FEEDBACK_LAB", "false")
        buildConfigField("boolean", "DEV_TOOLS", "false")
        // D-127 §九: whether the internally approved real core is registered (CoreRegistry.internal). Debug: yes. The local
        // optimized package: only with -Pgooseyarc.optRealCore=true (which also packs the core). Release: never.
        buildConfigField("boolean", "INTERNAL_CORES", "false")
        buildConfigField("boolean", "FC_ENABLED", "false")
        buildConfigField("boolean", "LOCAL_PLAY_VALIDATION", "false")
        buildConfigField("String", "PLAY_CORE_IDS", "\"\"")
    }

    signingConfigs {
        create("gooseyarcTest") {
            val path = signingProps.getProperty("storeFile")
            if (path != null) {
                storeFile = file(path)
                storePassword = signingProps.getProperty("storePassword")
                keyAlias = signingProps.getProperty("keyAlias")
                keyPassword = signingProps.getProperty("keyPassword")
            }
        }
    }

    flavorDimensions += "channel"
    productFlavors {
        create("web") {
            dimension = "channel"
            buildConfigField("String", "CHANNEL", "\"web\"")
            buildConfigField("String", "PRIVACY_URL", "\"${channels.getProperty("web.privacyPolicyUrl", "")}\"")
            buildConfigField("String", "SUPPORT_URL", "\"${channels.getProperty("web.supportUrl", "")}\"")
            // These are the legacy development variants, including webDual.
            buildConfigField("String", "CHANNEL_STATUS", "\"pending\"")
        }
        create("play") {
            dimension = "channel"
            buildConfigField("String", "CHANNEL", "\"play\"")
            buildConfigField("String", "PRIVACY_URL", "\"${channels.getProperty("play.privacyPolicyUrl", "")}\"")
            buildConfigField("String", "SUPPORT_URL", "\"${channels.getProperty("play.supportUrl", "")}\"")
            buildConfigField("String", "CHANNEL_STATUS", "\"${channels.getProperty("play.status")}\"")
        }
    }

    buildTypes {
        debug {
            buildConfigField("boolean","FEEDBACK_LAB",feedbackLab.toString())
            applicationIdSuffix = if (storageTestRun.isNotEmpty()) ".storagetest" else channels.getProperty("debugApplicationIdSuffix")
            versionNameSuffix = "+debug"
            buildConfigField("boolean", "DEV_TOOLS", "true")
            buildConfigField("boolean", "INTERNAL_CORES", "true")
            buildConfigField("boolean", "FC_ENABLED", includeFcDebug.toString())
            signingConfig = signingConfigs.getByName("gooseyarcTest")
            resValue("string", "launcher_label", if (storageTestRun.isNotEmpty()) "GooseyArc StorageTest" else "GooseyArc Dev")
        }
        release {
            // X-GPQ-04 (D-120): R8 code optimisation, shrinking and obfuscation, plus resource shrinking.
            // Keep rules: proguard-rules.pro (only what is reached by name). Diagnostics: build/outputs/mapping/.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = null
            resValue("string", "launcher_label", "GooseyArc")
        }
        // Production registry status depends on its validation mode, never on the other store.
        create("production") {
            initWith(getByName("release"))
            matchingFallbacks += "release"
            signingConfig = null
            buildConfigField("String", "CHANNEL", "\"production\"")
            buildConfigField("boolean", "FC_ENABLED", ("fc" in playCoreIds).toString())
            // Play inherits its own status and links from the flavor. Web overrides its development defaults below.
            buildConfigField("String", "PLAY_CORE_IDS", "\"${playCoreIds.joinToString(",")}\"")
            buildConfigField("boolean", "LOCAL_PLAY_VALIDATION", localPlayCandidate.toString())
            vcsInfo { include = false }
        }
        candidates.forEach { (profile, cores) ->
            create(profile) {
                initWith(getByName("release"))
                matchingFallbacks += "release"
                // Candidate identity is bound externally in candidates.json, including source-only rebuilds.
                vcsInfo { include = false }
                applicationIdSuffix = ".internal.$profile"
                versionNameSuffix = "-internal-$profile"
                signingConfig = signingConfigs.getByName("gooseyarcTest")
                buildConfigField("String", "CANDIDATE", "\"" + cores.joinToString(",") + "\"")
                resValue("string", "launcher_label", "GooseyArc Internal $profile")
            }
        }
        // Local test build of the release configuration (X-GPQ-05): the same R8 rules, signed with the test key, its own
        // package (.opt) so it never replaces a debug install. Never distributed.
        //  - built normally: exactly the release rules (black-box smoke test on a device);
        //  - with -Pgooseyarc.testOptimized=true (instrumentation): proguard-test-keep.pro is added so that what the
        //    test APK calls is not removed (it may still be renamed).
        create("optimized") {
            initWith(getByName("release"))
            matchingFallbacks += listOf("release")
            applicationIdSuffix = ".opt"
            versionNameSuffix = "+opt"
            signingConfig = signingConfigs.getByName("gooseyarcTest")
            if (findProperty("gooseyarc.testOptimized") == "true") proguardFiles("proguard-test-keep.pro")
            buildConfigField("boolean", "DEV_TOOLS", "true") // same release gate otherwise; lets tests open MockCore games
            // D-127: the first opt real-core run packed libga_mgba.so but registered only MockCore (the app keyed it on
            // BuildConfig.DEBUG), so every real-core test fell back to MockCore (mgba-opt rd-*-12111311)
            buildConfigField("boolean", "INTERNAL_CORES", (findProperty("gooseyarc.optRealCore") == "true").toString())
            testProguardFiles("proguard-androidtest.pro")
            resValue("string", "launcher_label", "GooseyArc Opt")
        }
    }

    // instrumentation tests run against debug, or against the R8-optimised local build when asked (X-GPQ-05)
    testBuildType = if (findProperty("gooseyarc.testOptimized") == "true") "optimized" else "debug"

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        // Native libraries stay uncompressed and 16 KB-aligned in the APK (FUNCTIONAL_SPEC §22.1).
        jniLibs {
            useLegacyPackaging = false
            // Preserve the exact upstream ELF digests in the optional unsigned OCR candidate.
            if (providers.gradleProperty("gooseyarc.ocrCandidate").orNull == "true") {
                keepDebugSymbols += setOf("**/libonnxruntime.so", "**/libonnxruntime4j_jni.so")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    androidResources {
        @Suppress("UnstableApiUsage")
        generateLocaleConfig = false
    }
}

kotlin { jvmToolchain(17) }

// Only the internal Play debug source set links Google's flexible update SDK.
android.sourceSets.maybeCreate("playDebug")
for (variant in listOf("playRelease", "playOptimized", "playProduction")) {
    android.sourceSets.maybeCreate(variant).java.srcDir("src/playStore/kotlin")
}

// ---- Bundle the audited component list and licence texts as assets (F-ABT-02) ----
val noticesDir = layout.buildDirectory.dir("generated/notices")
val generateNotices by tasks.registering(Copy::class) {
    from(rootProject.file("compliance/dependencies.json")) { rename { "components.json" } ; into("notices") }
    from(rootProject.file("compliance/components.json")) { rename { "inventory.json" } ; into("notices") } // open-source licences page
    from(rootProject.file("licenses")) { into("notices/licenses") }
    into(noticesDir)
}
// D-133: the release package carries only the licence texts of what is in it - every component of scope "shipped" in
// compliance/components.json and every about-page dependency (compliance/dependencies.json). Texts of components that
// only internal builds pack (mGBA, melonDS and their parts) stay in debug / optimized, whose licences page lists them.
@Suppress("UNCHECKED_CAST")
val releaseLicenceTexts: List<String> = run {
    val inv = groovy.json.JsonSlurper().parse(rootProject.file("compliance/components.json")) as Map<String, Any?>
    val deps = groovy.json.JsonSlurper().parse(rootProject.file("compliance/dependencies.json")) as Map<String, Any?>
    val shipped = (inv["components"] as List<Map<String, Any?>>).filter { it["scope"] == "shipped" }
        .flatMap { (it["licenseFiles"] as? List<String>).orEmpty() }
    val about = (deps["components"] as List<Map<String, Any?>>).mapNotNull { it["licenseFile"] as? String }
    (shipped + about).toSortedSet().toList().onEach { require(rootProject.file("licenses/$it").isFile) { "licenses/$it is missing" } }
}
val noticesReleaseDir = layout.buildDirectory.dir("generated/notices-release")
val generateReleaseNotices by tasks.registering(Copy::class) {
    inputs.property("texts", releaseLicenceTexts)
    from(rootProject.file("compliance/dependencies.json")) { rename { "components.json" } ; into("notices") }
    from(rootProject.file("compliance/components.json")) { rename { "inventory.json" } ; into("notices") }
    from(rootProject.file("licenses")) { include(releaseLicenceTexts); into("notices/licenses") }
    into(noticesReleaseDir)
}
// Keep the fictional Dex and long-run test options out of both production and the internal real-core pair.
listOf("debug", "optimized").forEach { android.sourceSets.getByName(it).java.srcDir("src/internalFixtures/kotlin") }
(candidates.keys + listOf("production", "release")).forEach {
    android.sourceSets.getByName(it).java.srcDir("src/product/kotlin")
}
android.sourceSets.getByName("debug").assets.srcDir(noticesDir)
android.sourceSets.getByName("optimized").assets.srcDir(noticesDir)
android.sourceSets.getByName("release").assets.srcDir(noticesReleaseDir)
tasks.matching { it.name.startsWith("merge") && it.name.endsWith("Assets") }.configureEach { dependsOn(generateNotices, generateReleaseNotices) }
tasks.matching { it.name.contains("Lint") || it.name.startsWith("lint") }.configureEach { dependsOn(generateNotices, generateReleaseNotices) }

// ---- Licence gate (compliance/RELEASE_GATES.md): every release-type package runs tools/check_licenses.py ----
// A channel that is "enabled" (formal release) needs --strict, where only owner-APPROVED components pass.
// Local unsigned trial builds run the dev gate (BLOCKED / UNKNOWN fail). Missing Python fails closed.
val gatePython = (findProperty("gooseyarc.python") as String?) ?: System.getenv("GOOSEYARC_PYTHON") ?: "python"
val licenceGateDev by tasks.registering(Exec::class) {
    group = "verification"; description = "Licence gate, development mode (BLOCKED / UNKNOWN fail)"
    workingDir = rootDir; commandLine(gatePython, "-I", "tools/check_licenses.py")
}
val licenceGateStrict by tasks.registering(Exec::class) {
    group = "verification"; description = "Licence gate, formal release (only APPROVED components pass)"
    workingDir = rootDir; commandLine(gatePython, "-I", "tools/check_licenses.py", "--strict")
}

// Keep both stores on the same production ID. Existing development data stays separate.
val playId = channels.getProperty("play.applicationId")
val playCode = channels.getProperty("play.versionCode").toInt()
val playName = channels.getProperty("play.versionName")
val expectedUploadPin = "91b70bcc898d97f6be4ad3511af7a15905ca887447f8b4e2456574e919274950"
val uploadPin = channels.getProperty("play.uploadCertificateSha256", "")
val firstBundle = webEnabled && channels.getProperty("play.prepareFirstBundle") == "true" &&
    channels.getProperty("play.status") == "pending" && channels.getProperty("play.consoleIdVerified") == "false" &&
    channels.getProperty("play.versionVerified") == "true" && playCode == 1 &&
    channels.getProperty("play.signing") == "play-managed-separate-upload" && uploadPin == expectedUploadPin
androidComponents.onVariants(androidComponents.selector().withBuildType("production")) { variant ->
    val web = variant.name == "webProduction"
    val code = if (web) channels.getProperty("web.versionCode").toInt() else playCode
    val releaseName = if (web) channels.getProperty("web.versionName") else playName
    variant.applicationId.set(playId)
    if (web) {
        requireNotNull(variant.buildConfigFields).put("CHANNEL_STATUS", com.android.build.api.variant.BuildConfigField(
            "String", "\"${channels.getProperty("web.status")}\"", "Website distribution"))
        for ((key, page) in mapOf("PRIVACY_URL" to "app-privacy", "SUPPORT_URL" to "support", "SOURCE_INFO_URL" to "source")) {
            requireNotNull(variant.buildConfigFields).put(key, com.android.build.api.variant.BuildConfigField(
                "String", "\"https://gooseyarc.com/zh/$page/\"", "Website distribution"))
        }
    } else if (firstBundle) {
        // A pending first bundle can run locally without claiming an enabled Play channel.
        // This does not set localPlayCandidate or change the strict packaging gates.
        requireNotNull(variant.buildConfigFields).put("LOCAL_PLAY_VALIDATION", com.android.build.api.variant.BuildConfigField(
            "boolean", "true", "Pending first Play bundle"))
    }
    variant.outputs.forEach {
        it.versionCode.set(code)
        it.versionName.set(releaseName)
    }
    tasks.register(if (web) "verifyWebIdentity" else "verifyPlayIdentity") {
        group = "verification"
        val actualId = variant.applicationId
        val output = variant.outputs.single()
        doLast {
            check(actualId.get() == playId && playId != channels.getProperty("applicationId"))
            check(!playId.contains(".internal.") && playId.matches(Regex("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+")))
            check(output.versionCode.get() == code && code > 0)
            check(output.versionName.get() == releaseName && !releaseName.contains("dev", ignoreCase = true))
            if (web) check(code == 7 && releaseName == "1.0.6" && code > playCode)
            check(android.buildTypes.getByName("production").signingConfig == null)
            println("Unsigned production identity $playId $code $releaseName")
        }
    }
}

val verifyLocalPlayCandidate by tasks.registering {
    group = "verification"
    dependsOn(licenceGateDev, "verifyPlayIdentity")
    doLast {
        check(localPlayCandidate && playId == "com.gooseyarc.emulator" && playName == "1.0.0")
        check(playCoreIds == productionCores)
        check(channels.getProperty("play.signing") == "play-managed-separate-upload")
        listOf("play.privacyPolicyUrl", "play.supportUrl", "sourceInfoUrl", "sourceCodeUrl", "translationModelUrl").forEach {
            val uri = URI(channels.getProperty(it, ""))
            check(uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.userInfo == null)
        }
        logger.warn("UNSIGNED LOCAL PLAY CANDIDATE. No distribution or Play submission authorization.")
    }
}

// Public DER certificate digests used by the offline signing tool.
val expectedApplicationPin = "2e615e7b0d822a071beef1dd1e2c08248ed04f6bd02f72f12604416f3dfef326"
val applicationPin = channels.getProperty("play.applicationCertificateSha256", "")
val playEnabled = channels.getProperty("play.status") == "enabled" &&
    channels.getProperty("play.consoleIdVerified") == "true" && channels.getProperty("play.versionVerified") == "true" &&
    channels.getProperty("play.signing") == "play-managed-separate-upload" && uploadPin == expectedUploadPin
val productionGate by tasks.registering {
    group = "verification"
    dependsOn(licenceGateStrict, "verifyPlayIdentity")
    doLast {
        check((webEnabled || playEnabled) && !allowLocalPackaging && storageTestRun.isEmpty()) { "No verified production channel" }
        check(playId == "com.gooseyarc.emulator" && playName == "1.0.0")
        check(!localPlayCandidate && approvedPlayCoreIds == productionCores) { "Missing approved production cores" }
        check(applicationPin == expectedApplicationPin && applicationPin != uploadPin) { "Independent application certificate required" }
        listOf("$productionLinks.privacyPolicyUrl", "$productionLinks.supportUrl", "sourceInfoUrl", "sourceCodeUrl", "translationModelUrl").forEach { key ->
            val uri = URI(channels.getProperty(key, ""))
            check(uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.userInfo == null) { "Check $key" }
        }
    }
}
val webProductionGate by tasks.registering {
    group = "verification"
    dependsOn(productionGate, "verifyWebIdentity")
    doLast { check(webEnabled) { "Website APK requires approved web status and a verified common version" } }
}
val playProductionGate by tasks.registering {
    group = "verification"
    dependsOn(productionGate)
    doLast {
        check(playEnabled || firstBundle) { "Play bundle needs verified Console identity, version and independent upload certificate" }
        for (key in listOf("privacyPolicyUrl", "supportUrl")) {
            check(channels.getProperty("play.$key") == channels.getProperty("$productionLinks.$key")) { "Shared production URL mismatch: $key" }
        }
    }
}
tasks.matching { it.name == "preWebProductionBuild" || it.name == "packageWebProduction" }.configureEach {
    dependsOn(webProductionGate)
}
tasks.matching { it.name in setOf("packagePlayProductionBundle", "signPlayProductionBundle", "bundlePlayProduction") }.configureEach {
    dependsOn(if (localPlayCandidate) verifyLocalPlayCandidate else playProductionGate)
}
// Materialise production notices separately. Never reuse the internal profile's directory or stale outputs.
val playNotices = layout.buildDirectory.dir("generated/playProductionNotices")
val generatePlayNotices by tasks.registering(Exec::class) {
    dependsOn(if (localPlayCandidate) verifyLocalPlayCandidate else productionGate)
    mustRunAfter(webProductionGate, playProductionGate)
    workingDir = rootDir
    commandLine(gatePython, "-I", "tools/candidate.py", if (localPlayCandidate) "playCandidate" else "playProduction", playNotices.get().asFile.absolutePath)
    outputs.dir(playNotices)
    outputs.upToDateWhen { false }
}
android.sourceSets.getByName("production").assets.srcDir(playNotices)
tasks.matching { it.name in setOf("prePlayProductionBuild", "mergePlayProductionAssets", "preWebProductionBuild", "mergeWebProductionAssets") ||
    (it.name.contains("Lint") && it.name.contains("Production")) }.configureEach { dependsOn(generatePlayNotices) }

androidComponents.beforeVariants { v ->
    if (localPlayCandidate && v.buildType == "production" && v.productFlavors.any { it.second == "web" }) v.enable = false
    if (v.buildType in candidates.keys && v.productFlavors.any { it.second == "play" }) v.enable = false
}
// Keep OCR and tokenization local. Only a signed digest for the optional weights travels in the base.
android.androidResources.noCompress += "gam"
val localPack = providers.environmentVariable("GOOSEYARC_TRANSLATION_DIR").orElse("missing-translation-assets")
val packDir = layout.buildDirectory.dir("generated/translationAssets")
val checkTranslationPack = tasks.register<Exec>("checkTranslationPack") {
    workingDir = rootDir
    commandLine(gatePython, "-I", "tools/translation/verify_assets.py", localPack.get())
}
val prepareTranslationPack = tasks.register<Sync>("prepareTranslationPack") {
    dependsOn(checkTranslationPack)
    from(localPack)
    include("translation/bpe.gam", "translation/braille.gam")
    into(packDir)
    val digest = "df94ff80014c801dbd53914c662d8735cdeb72f5088702944e8035856480aa9e"
    inputs.property("expectedWeights", digest)
    doLast {
        packDir.get().file("translation/weights.sha256").asFile.writeText("$digest\n", Charsets.US_ASCII)
    }
}
// Optional local evaluation. No download or production asset changes.
providers.environmentVariable("GOOSEYARC_EN_ZH_DIR").orNull?.let { source ->
    val output = layout.buildDirectory.dir("generated/englishTranslationDebug")
    val inputsByHash = mapOf(
        "weights-opus.gam" to "499454abb4398882b1499a91f19e159fc41a6c497a4d688866706352a32adcea",
        "tokens.gam" to "248af39a4c5df36376d45c12934a5a29df10fd61dda610e6b30d55a7b5b70a7a",
    )
    val prepare = tasks.register<Sync>("prepareEnglishTranslationDebug") {
        from(source) { include(inputsByHash.keys); into("translation/en-zh") }
        into(output)
        inputs.property("expectedFiles", inputsByHash)
        doLast {
            for ((name, digest) in inputsByHash) {
                val sha = MessageDigest.getInstance("SHA-256")
                output.get().file("translation/en-zh/$name").asFile.inputStream().use { input ->
                    val bytes = ByteArray(65536)
                    while (true) {
                        val n = input.read(bytes)
                        if (n < 0) break
                        sha.update(bytes, 0, n)
                    }
                }
                check(sha.digest().joinToString("") { "%02x".format(it) } == digest) { "Invalid $name" }
            }
        }
    }
    android.sourceSets.getByName("debug").assets.srcDir(prepare)
}
val packProfiles = listOf("dual", "production") + if (providers.environmentVariable("GOOSEYARC_TRANSLATION_DIR").isPresent) listOf("debug") else emptyList()
packProfiles.forEach { profile ->
    android.sourceSets.getByName(profile).assets.srcDir(packDir)
    val suffix = profile.replaceFirstChar { it.uppercaseChar() }
    tasks.matching {
        (it.name.startsWith("merge") && it.name.endsWith(suffix + "Assets")) ||
            (it.name.contains("Lint", ignoreCase = true) && it.name.contains(suffix))
    }.configureEach { dependsOn(prepareTranslationPack) }
}
fun writeRuntimeGraph(graph: org.gradle.api.artifacts.Configuration, deps: File) {
    deps.parentFile.mkdirs()
    val ids = graph.incoming.resolutionResult.allComponents.map { component ->
        when (val id = component.id) {
            is org.gradle.api.artifacts.component.ProjectComponentIdentifier -> id.projectPath
            is org.gradle.api.artifacts.component.ModuleComponentIdentifier -> id.displayName
            else -> error("Unregistered runtime dependency: $id")
        }
    }
    deps.writeText(ids.sorted().joinToString("\n", postfix = "\n"))
}

tasks.register("exportWebRuntime") {
    dependsOn(webProductionGate, generatePlayNotices)
    val graph = provider { configurations.getByName("webProductionRuntimeClasspath") }
    val destination = layout.buildDirectory.file("outputs/webProduction/production.runtime.txt")
    doLast { writeRuntimeGraph(graph.get(), destination.get().asFile) }
}
tasks.register("exportPlayRuntime") {
    dependsOn(generatePlayNotices, ":engine:runtime:stripReleaseDebugSymbols")
    productionCores.forEach { dependsOn(":cores:$it:stripReleaseDebugSymbols") }
    val graph = provider { configurations.getByName("playProductionRuntimeClasspath") }
    val destination = layout.buildDirectory.file("outputs/playProduction/production.runtime.txt")
    doLast { writeRuntimeGraph(graph.get(), destination.get().asFile) }
}

candidates.keys.forEach { profile ->
    val suffix = profile.replaceFirstChar { it.uppercaseChar() }
    val assets = layout.buildDirectory.dir("generated/candidate/$profile")
    val notices = tasks.register<Exec>("generate${suffix}Notices") {
        workingDir = rootDir
        commandLine(gatePython, "-I", "tools/candidate.py", profile, assets.get().asFile.absolutePath)
        inputs.files(rootProject.fileTree("licenses"), rootProject.file("tools/candidate.py"),
            rootProject.file("compliance/components.json"), rootProject.file("compliance/dependencies.json"))
        outputs.dir(assets)
    }
    android.sourceSets.getByName(profile).assets.srcDir(assets)
    val graph = provider { configurations.getByName("web${suffix}RuntimeClasspath") }
    tasks.matching { it.name == "assembleWeb$suffix" }.configureEach {
        dependsOn(":engine:runtime:stripReleaseDebugSymbols")
        candidates.getValue(profile).forEach { dependsOn(":cores:$it:stripReleaseDebugSymbols") }
        doLast {
            val dir = layout.buildDirectory.dir("outputs/apk/web/$profile").get().asFile
            val deps = dir.resolve("runtime.txt")
            writeRuntimeGraph(graph.get(), deps)
            val audit = providers.exec {
                workingDir = rootDir
                commandLine(gatePython, "-I", "tools/audit_candidate.py", profile,
                    dir.resolve("app-web-$profile.apk"), deps, dir.resolve("sbom.cdx.json"))
            }
            logger.lifecycle(audit.standardOutput.asText.get().trim())
        }
    }
    tasks.matching { it.name == "preWeb${suffix}Build" }.configureEach { dependsOn(notices, licenceGateDev) }
}
tasks.matching { it.name == "preWebReleaseBuild" || it.name == "prePlayReleaseBuild" }.configureEach {
    val channel = if (name.contains("Web")) "web" else "play"
    doFirst {
        check(allowLocalPackaging && channels.getProperty("$channel.status") == "pending") {
            "Only explicitly requested local MockCore trials are available"
        }
    }
}

// ---- Refuse release packaging while a channel is "pending" (F-DIST-03) ----
tasks.configureEach {
    val n = name
    if ((n.startsWith("assemble") || n.startsWith("bundle")) && n.endsWith("Release")) {
        val ch0 = if (n.contains("Web")) "web" else if (n.contains("Play")) "play" else null
        dependsOn(if (ch0 != null && channels.getProperty("$ch0.status") == "enabled") licenceGateStrict else licenceGateDev)
        // D-078: after packaging, no internal-only core (mGBA, melonDS) may be inside a release package.
        if (ch0 != null) doLast {
            val outs = fileTree(layout.buildDirectory.dir("outputs")) {
                include(if (n.startsWith("bundle")) "bundle/${ch0}Release/*.aab" else "apk/$ch0/release/*.apk")
            }.files.map { it.absolutePath }
            if (outs.isEmpty()) throw GradleException("No release artifact to verify")
            val r = providers.exec { commandLine(listOf(gatePython, "-I", rootProject.file("tools/check_release_cores.py").absolutePath) + outs); isIgnoreExitValue = true }
            logger.lifecycle(r.standardOutput.asText.get().trim())
            if (r.result.get().exitValue != 0) throw GradleException("Release core or notice verification failed")
        }
        doFirst {
            val ch = if (n.contains("Web")) "web" else if (n.contains("Play")) "play" else null
            if (ch != null && channels.getProperty("$ch.status") == "enabled") {
                throw GradleException("No approved production registry yet. MockCore is restricted to local trials.")
            }
            if (ch != null && !allowLocalPackaging) {
                throw GradleException("Release configuration '$ch' is pending owner confirmation (release-config/channels.properties). Use -Pgooseyarc.allowLocalPackaging=true for a local unsigned trial build only.")
            }
        }
    }
    if (n.startsWith("package") && n.endsWith("Debug")) {
        doFirst {
            if (signingProps.getProperty("storeFile") == null) {
                throw GradleException("Missing release-config/local-signing.properties. Run tools/make_test_keystore.ps1 (see BUILDING.md). The shared ~/.android/debug.keystore is intentionally not used.")
            }
        }
    }
}

dependencies {
    implementation(project(":core:designsystem"))
    implementation(project(":core:data"))
    implementation(project(":engine:runtime"))
    implementation(project(":feature:library"))
    implementation(project(":feature:game"))
    implementation(project(":feature:saves"))
    implementation(project(":feature:dex"))
    implementation(project(":core:gamedata"))
    implementation(project(":feature:settings"))
    implementation(project(":feature:about"))
    listOf("debug", "optimized", "release").forEach { add(it + "Implementation", project(":cores:mock")) }
    candidates.forEach { (profile, cores) ->
        cores.forEach { add(profile + "Implementation", project(":cores:$it")) }
    }
    productionCores.forEach { add("productionImplementation", project(":cores:$it")) }
    // Core Phase 1/2 (D-078): the real mGBA core is packaged in debug builds only - never in a release package.
    if (includeFcDebug) debugImplementation(project(":cores:fc"))
    debugImplementation(project(":cores:mgba"))
    // D-125: the local R8 test build (optimized, own .opt package, test key, never distributed) carries the real core
    // only when asked with -Pgooseyarc.optRealCore=true; release never does (tools/check_release_cores.py).
    if (findProperty("gooseyarc.optRealCore") == "true") add("optimizedImplementation", project(":cores:mgba"))
    // The local debug and optimized variants use the same core selection for melonDS and mGBA.
    debugImplementation(project(":cores:melonds"))
    if (findProperty("gooseyarc.optRealCore") == "true") add("optimizedImplementation", project(":cores:melonds"))

    // The Play Core SDK has separate distribution terms. Exercise it in the
    // Play development variant only. The store route is also built with no SDK.
    add("playDebugImplementation", "com.google.android.play:app-update:2.1.0")
    testImplementation(libs.junit)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.coroutines.android)
    debugImplementation(libs.compose.ui.tooling)

    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    debugImplementation(libs.compose.ui.test.manifest)
    "optimizedImplementation"(libs.compose.ui.test.manifest) // local test build only (createComposeRule activity)
}

// ---- Core Phase 2 test programs: generated at build time by tools/make_code_test_roms.py (self-made, no game data).
// ROM-type files are never committed (tools/check_independence.py), so the androidTest assets come from here.
val codeTestRoms = layout.buildDirectory.dir("generated/testroms")
val generateCodeTestRoms by tasks.registering(Exec::class) {
    val py = (findProperty("gooseyarc.python") as String?) ?: System.getenv("GOOSEYARC_PYTHON") ?: "python"
    val script = rootProject.file("tools/make_code_test_roms.py")
    inputs.file(script)
    outputs.dir(codeTestRoms)
    commandLine(py, "-I", script.absolutePath, codeTestRoms.get().asFile.absolutePath)
}
// D-133: the self-made NDS test program (tools/make_nds_test_rom.py, built with the project NDK's clang / lld).
val ndsTestRoms = layout.buildDirectory.dir("generated/ndstestroms")
val generateNdsTestRoms by tasks.registering(Exec::class) {
    val py = (findProperty("gooseyarc.python") as String?) ?: System.getenv("GOOSEYARC_PYTHON") ?: "python"
    val script = rootProject.file("tools/make_nds_test_rom.py")
    inputs.file(script)
    outputs.dir(ndsTestRoms)
    commandLine(py, "-I", script.absolutePath, ndsTestRoms.get().asFile.absolutePath, "--ndk", android.ndkDirectory.absolutePath)
}
android.sourceSets.getByName("androidTest").assets.srcDir(codeTestRoms)
android.sourceSets.getByName("androidTest").assets.srcDir(ndsTestRoms)
tasks.matching { it.name.startsWith("merge") && it.name.contains("AndroidTest") && it.name.endsWith("Assets") }.configureEach { dependsOn(generateCodeTestRoms, generateNdsTestRoms) }
