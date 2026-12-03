import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.konan.target.Family

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.dokka)
    alias(libs.plugins.maven.publish)
}

// Coordinates and POM metadata come from gradle.properties (GROUP, VERSION_NAME, POM_*).
group = providers.gradleProperty("GROUP").get()
version = providers.gradleProperty("VERSION_NAME").get()

kotlin {
    explicitApi()

    macosArm64()
    macosX64()
    linuxX64()
    linuxArm64()

    targets.withType<KotlinNativeTarget>()
        .matching { it.konanTarget.family == Family.OSX }
        .configureEach {
            compilations.getByName("main").cinterops.create("machtime") {
                definitionFile.set(project.file("src/nativeInterop/cinterop/machtime.def"))
            }
        }

    sourceSets {
        all {
            languageSettings.optIn("kotlinx.cinterop.ExperimentalForeignApi")
        }
        commonMain.dependencies {
            api(libs.kotlinx.coroutines.core)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}

dokka {
    moduleName.set("procwatch")
    dokkaSourceSets.configureEach {
        includes.from("Module.md")
    }
}
