// SPDX-FileCopyrightText: 2026 The Elkslop contributors
// SPDX-License-Identifier: BSD-3-Clause

plugins {
    kotlin("multiplatform")
}

// The desktop front end is JVM-only (Swing + javax.sound). All emulation lives
// in the platform-independent :electron and :cpu modules.
kotlin {
    jvm {
        // Java 17 bytecode and API, whichever JDK runs the build, so the jar runs on 17+.
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
            freeCompilerArgs.add("-Xjdk-release=17")
        }
    }

    sourceSets {
        jvmMain.dependencies {
            implementation(project(":electron"))
            implementation(project(":debugger"))
            implementation(project(":devkit"))
            implementation(project(":dap"))
        }
        jvmTest.dependencies { implementation(kotlin("test")) }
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

val mainCompilation = kotlin.jvm().compilations.getByName("main")
val mainClassName = "elkslop.desktop.MainKt"

tasks.register<JavaExec>("run") {
    group = "application"
    description = "Open the emulator window. Pass options with --args=\"...\"."
    mainClass.set(mainClassName)
    classpath(mainCompilation.output.allOutputs)
    mainCompilation.runtimeDependencyFiles?.let { classpath(it) }
    workingDir = rootProject.projectDir
    jvmArgs("-Dapple.awt.application.name=Elkslop")
}

tasks.register<Jar>("fatJar") {
    group = "distribution"
    description = "Build a self-contained runnable jar in desktop/build/libs."
    archiveBaseName.set("elkslop")
    manifest { attributes("Main-Class" to mainClassName) }
    from(mainCompilation.output.allOutputs)
    from({ mainCompilation.runtimeDependencyFiles?.filter { it.name.endsWith(".jar") }?.map { zipTree(it) } })
    exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "META-INF/versions/**/module-info.class")
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
}

// Native packages built by jpackage, with a trimmed Java runtime inside, so they
// run on machines without Java. jpackage builds only for the OS it runs on:
// packageApp works everywhere; packageDmg needs macOS. jpackage comes with
// JDK 17+; this uses the JDK that runs Gradle (JAVA_HOME).
val fatJar = tasks.named<Jar>("fatJar")
val packageInput = layout.buildDirectory.dir("jpackage/input")
val packageOutput = layout.buildDirectory.dir("jpackage")

val packageInputSync = tasks.register<Sync>("packageInput") {
    from(fatJar)
    // The cassettes that ship with the repository. The app's Insert Tape opens here.
    from(rootProject.file("tapes")) {
        include("README.md", "intro-english.uef", "intro-german.uef", "peeko-english.uef")
        into("tapes")
    }
    // And the Plus 3's Welcome disc, where Insert Disc opens.
    from(rootProject.file("discs")) {
        include("README.md", "welcome.adf")
        into("discs")
    }
    into(packageInput)
}

// The acorn from AppIcon.kt, in the format this OS's packages use; without one,
// jpackage gives the app Java's Duke icon.
val hostOs = org.gradle.internal.os.OperatingSystem.current()
val iconFile = layout.buildDirectory.file(
    "jpackage/icon/Elkslop." + when {
        hostOs.isMacOsX -> "icns"
        hostOs.isWindows -> "ico"
        else -> "png"
    },
)
val appIcon = tasks.register<JavaExec>("appIcon") {
    description = "Write the app icon for jpackage."
    mainClass.set("elkslop.desktop.IconExportKt")
    classpath(mainCompilation.output.allOutputs)
    mainCompilation.runtimeDependencyFiles?.let { classpath(it) }
    args(iconFile.get().asFile.path)
    outputs.file(iconFile)
}

fun registerPackage(name: String, type: String, what: String) = tasks.register<Exec>(name) {
    group = "distribution"
    description = "Build $what in desktop/build/jpackage, with its own Java runtime."
    dependsOn(packageInputSync, appIcon)
    inputs.dir(packageInput)
    inputs.file(iconFile)
    val os = hostOs
    val jpackage = File(System.getProperty("java.home"), "bin/" + if (os.isWindows) "jpackage.exe" else "jpackage")
    val outputDir = packageOutput.get().asFile
    val appName = "Elkslop"
    outputs.dir(outputDir.resolve(type))
    doFirst {
        if (!jpackage.canExecute()) throw GradleException("No jpackage at $jpackage. Run Gradle with a JDK 17+.")
        // jpackage refuses to overwrite earlier output.
        outputDir.resolve(type).deleteRecursively()
    }
    executable = jpackage.path
    args(
        "--type", type,
        "--name", appName,
        "--app-version", "1.0.0",
        "--vendor", "The Elkslop contributors",
        "--description", "Acorn Electron emulator",
        "--input", packageInput.get().asFile.path,
        "--main-jar", fatJar.get().archiveFileName.get(),
        "--main-class", mainClassName,
        // Swing, AWT and javax.sound; jlink leaves the rest of the JDK out.
        "--add-modules", "java.desktop",
        "--java-options", "-Dapple.awt.application.name=$appName",
        "--icon", iconFile.get().asFile.path,
        "--dest", outputDir.resolve(type).path,
    )
    if (os.isMacOsX) args("--mac-package-name", appName)
}

registerPackage("packageApp", "app-image", "a standalone application (Elkslop.app on macOS)")
registerPackage("packageDmg", "dmg", "a macOS disk image")
