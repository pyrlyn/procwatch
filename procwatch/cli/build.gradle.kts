plugins {
    alias(libs.plugins.kotlin.multiplatform)
}

kotlin {
    listOf(macosArm64(), macosX64(), linuxX64(), linuxArm64()).forEach { target ->
        target.binaries.executable {
            entryPoint = "procwatch.cli.main"
            baseName = "procwatch"
        }
    }

    sourceSets {
        commonMain.dependencies {
            implementation(project(":procwatch"))
        }
    }
}
