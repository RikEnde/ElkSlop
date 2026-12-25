// SPDX-FileCopyrightText: 2026 The Elkslop contributors
// SPDX-License-Identifier: BSD-3-Clause

plugins {
    kotlin("multiplatform")
}

// Runs an Electron on the host without a window: the emulation thread, sound,
// typing, media and state files, options, headless runs and debugging from an
// editor. A front end such as :desktop adds the window. No AWT or Swing here.
kotlin {
    jvm {
        // Java 17 bytecode and API, whichever JDK runs the build, so the jar runs on 17+.
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
            freeCompilerArgs.add("-Xjdk-release=17")
        }
    }

    sourceSets {
        commonMain.dependencies { api(project(":electron")) }
        jvmMain.dependencies {
            api(project(":debugger"))
            api(project(":dap"))
            implementation(project(":devkit"))
        }
        commonTest.dependencies { implementation(kotlin("test")) }
        jvmTest.dependencies { implementation(project(":devkit")) }
    }
}

// The ROMs go in the jar, so the emulator runs from any directory (--roms DIR
// still overrides them). Only the ones the models need: roms/ may hold others.
val romResources = tasks.register<Sync>("romResources") {
    from(rootProject.file("roms")) {
        include("os.rom", "basic.rom", "plus1.rom", "adfs.rom")
        into("elkslop/roms")
    }
    into(layout.buildDirectory.dir("generated/romResources"))
}
kotlin.sourceSets.getByName("jvmMain").resources.srcDir(romResources)

// Files the tests read from the repository, so Gradle reruns them when one changes.
// The ROMs already count, as resources.
tasks.withType<Test>().configureEach {
    inputs.files(
        listOf("tapes/intro-english.uef", "discs/welcome.adf", "programs/greeting.asm", "programs/hello.bas").map { rootProject.file(it) },
    ).withPropertyName("testMedia")
}
