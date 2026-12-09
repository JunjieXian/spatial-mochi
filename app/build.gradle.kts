import com.sprixel.gradle.EditorVolumeSize
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.compose.compiler)
}

val editorContainerSettings = providers.fileContents(
    layout.projectDirectory.file("../editor-scene/UserSettings/EditorContainerSettings.json"),
).asText
val editorVolumeSnapshot = layout.projectDirectory.file("src/main/assets/scenes/editor-container-size.properties")
val editorVolumeSnapshotText = providers.fileContents(editorVolumeSnapshot).asText
val editorVolume = EditorVolumeSize.resolve(editorContainerSettings.orNull) {
    editorVolumeSnapshotText.orNull
}
val editorVolumeSize = editorVolume.volume()

android {
    namespace = "com.sprixel.spatialpet"
    compileSdk = 35
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = "com.sprixel.spatialpet"
        minSdk = 35
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"

        manifestPlaceholders["editorVolumeDefaultSize"] = editorVolumeSize.manifestSize()
        manifestPlaceholders["editorVolumeDefaultSizeUnit"] = editorVolumeSize.manifestUnit()

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters.add("arm64-v8a") }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
    }

    androidResources {
        noCompress += listOf("bundle", "glb", "usdz")
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_11)
    }
}

val fallbackReason = editorVolume.fallbackReason()
if (fallbackReason == null) {
    val syncEditorContainerSize by tasks.registering(WriteProperties::class) {
        destinationFile.set(editorVolumeSnapshot)
        editorVolumeSize.snapshotProperties().forEach { (key, value) -> property(key, value) }
    }
    tasks.named("preBuild") { dependsOn(syncEditorContainerSize) }
} else {
    val fallbackMessage =
        "$fallbackReason Using ${editorVolumeSnapshot.asFile.name} " +
            "(${editorVolumeSize.manifestSize()} ${editorVolumeSize.manifestUnit()})."
    val reportEditorContainerSizeFallback by tasks.registering {
        doLast { logger.lifecycle(fallbackMessage) }
    }
    tasks.named("preBuild") { dependsOn(reportEditorContainerSizeFallback) }
}

val editorBundle = layout.projectDirectory.file("../editor-scene/Build/editor-scene.bundle")
val syncEditorBundle by tasks.registering(Copy::class) {
    val bundleFile = editorBundle.asFile
    from(bundleFile)
    into(layout.projectDirectory.dir("src/main/assets/scenes"))
    onlyIf { bundleFile.isFile }
}
tasks.named("preBuild") { dependsOn(syncEditorBundle) }

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(platform(libs.spatial.bom))
    implementation(libs.spatial.core)
    implementation(libs.spatial.ui.platform)
    implementation(libs.spatial.ui.foundation)
    implementation(libs.spatial.ui.design)
    implementation(libs.spatial.ui.sense)
    implementation(libs.spatial.ui.tracking)
    implementation(libs.androidx.annotation)
    implementation(libs.androidx.appcompat)
    implementation(libs.okhttp)
    testImplementation(libs.junit)
    testImplementation("org.json:json:20180813")
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
}

configurations.all {
    resolutionStrategy {
        exclude("androidx.compose.ui", "ui")
        exclude("androidx.compose.ui", "ui-graphics")
        exclude("androidx.compose.ui", "ui-text")
        exclude("androidx.compose.foundation", "foundation")
    }
}
