// SPDX-License-Identifier: GPL-3.0-only
import java.security.MessageDigest
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.type.ArtifactTypeDefinition
import org.gradle.process.CommandLineArgumentProvider

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// Each profile opts in independently. Default production continues to fall back to release.
val debugOcr = providers.gradleProperty("gooseyarc.ocr").orNull == "true"
val optimizedOcr = providers.gradleProperty("gooseyarc.ocrOptimized").orNull == "true"
val candidateOcr = providers.gradleProperty("gooseyarc.ocrCandidate").orNull == "true"
val ocrVariants = listOfNotNull("debug".takeIf { debugOcr }, "optimized".takeIf { optimizedOcr },
    "production".takeIf { candidateOcr })

android {
    namespace = "xyz.goosegba.arc.feature.game"
    compileSdk = rootProject.extra["gaCompileSdk"] as Int
    defaultConfig { minSdk = rootProject.extra["gaMinSdk"] as Int }
    buildFeatures { compose = true }
    for (variant in ocrVariants) {
        if (variant != "debug") buildTypes.create(variant) {
            initWith(buildTypes.getByName("release"))
            matchingFallbacks += "release"
        }
        buildTypes.getByName(variant).consumerProguardFiles(
            rootProject.file("compliance/ocr/production-candidate/consumer-rules.pro"))
    }
    sourceSets {
        for (variant in ocrVariants) getByName(variant) {
            java.srcDir("src/ocr/kotlin")
            if (variant != "production") assets.srcDir(rootProject.file("compliance/ocr/ort/assets"))
            manifest.srcFile(rootProject.file("compliance/ocr/ort/AndroidManifest.xml"))
        }
        if (!debugOcr) getByName("debug").java.srcDir("src/noOcr/kotlin")
        getByName("release").java.srcDir("src/noOcr/kotlin")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin { jvmToolchain(17) }

if (ocrVariants.isNotEmpty()) {
    for (variant in ocrVariants) {
        android.sourceSets.matching { it.name == "test" + variant.replaceFirstChar(Char::uppercaseChar) }.configureEach {
            java.srcDir("src/ocrTest/kotlin")
        }
    }
    val root = providers.gradleProperty("gooseyarc.ocrAssets").orNull
        ?.takeIf { it.isNotBlank() }?.let { rootProject.file(it) } ?: file("src/ocr/assets")
    // Stage the model and its notices as a single verified set. Never copy
    // unrelated files alongside it, even when the source is a local folder.
    val manifest = rootProject.file("compliance/ocr/model/origin.json")
    val record = groovy.json.JsonSlurper().parse(manifest) as Map<*, *>
    val pins = record["asset_sha256"] as Map<*, *>
    val expected = listOf("tiny.onnx", "dictionary.utf8", "LICENSE.apache-2.0", "NOTICE.txt")
        .associateWith { pins[it] as String }
    val prepare = tasks.register<Sync>("prepareOcrDebugAssets") {
        inputs.properties(expected)
        from(root) {
            include(expected.keys.map { "ocr/$it" })
            includeEmptyDirs = false
        }
        val labels = rootProject.file("compliance/ocr/candidate-review/labels")
        from(labels) {
            include("tiny.onnx.CHANGES.txt", "dictionary.utf8.CHANGES.txt")
            into("ocr")
        }
        into(layout.buildDirectory.dir("generated/ocrDebugAssets"))
        doFirst {
            for (name in listOf("tiny.onnx", "dictionary.utf8")) {
                val label = labels.resolve("$name.CHANGES.txt").readText()
                check(label.contains(expected.getValue(name))) { "Missing modification notice for $name" }
            }
            for ((name, hash) in expected) {
                val asset = root.resolve("ocr/$name")
                check(asset.isFile) { "Missing OCR asset $name" }
                val digest = MessageDigest.getInstance("SHA-256").digest(asset.readBytes())
                check(digest.joinToString("") { "%02x".format(it) } == hash) { "OCR asset mismatch for $name" }
            }
        }
    }
    val preparedCandidate = if (candidateOcr) {
        // Verify the AAR selected on the actual game runtime graph, not a local lookalike.
        val resolved = providers.provider {
            configurations.getByName("productionRuntimeClasspath").incoming.artifactView {
                attributes.attribute(ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE, "aar")
                componentFilter { id ->
                    id is ModuleComponentIdentifier && id.group == "com.microsoft.onnxruntime" &&
                        id.module == "onnxruntime-android" && id.version == "1.32.0"
                }
            }.files.singleFile
        }
        val stage = layout.buildDirectory.dir("generated/ocrProductionCandidate")
        val checker = rootProject.file("tools/translation/ocr/android_candidate.py")
        val python = providers.gradleProperty("gooseyarc.python")
            .orElse(providers.environmentVariable("GOOSEYARC_PYTHON")).orElse("python")
        tasks.register<Exec>("prepareOcrCandidate") {
            inputs.file(resolved)
            inputs.files(checker, rootProject.file("compliance/optional-internal.json"))
            inputs.dir(rootProject.file("compliance/ocr"))
            inputs.files(expected.keys.map { root.resolve("ocr/$it") })
            outputs.dir(stage)
            workingDir(rootDir)
            commandLine(python.get(), "-I", "-B", checker.absolutePath, "--assets", root.absolutePath,
                "--stage", stage.get().asFile.absolutePath)
            argumentProviders.add(CommandLineArgumentProvider { listOf("--aar", resolved.get().absolutePath) })
        }
    } else null
    for (variant in ocrVariants) {
        val producer = if (variant == "production") checkNotNull(preparedCandidate) else prepare
        android.sourceSets.getByName(variant).assets.srcDir(producer)
        // AGP resolves the DirectorySet without carrying the producer into a
        // library asset merge. A clean build must not depend on a stale stage.
        val name = variant.replaceFirstChar(Char::uppercaseChar)
        tasks.matching { it.name == "generate" + name + "Assets" || it.name == "merge" + name + "Assets" }
            .configureEach { dependsOn(producer) }
    }
}

dependencies {
    for (variant in ocrVariants) add(variant + "Implementation", "com.microsoft.onnxruntime:onnxruntime-android:1.32.0")
    implementation(project(":core:designsystem"))
    implementation(project(":core:data"))
    implementation(project(":engine:api"))
    implementation(project(":engine:runtime"))
    implementation(project(":feature:library"))
    implementation(project(":feature:saves"))
    implementation(project(":core:gamedata"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.coroutines.android)
    testImplementation(libs.junit)
}
