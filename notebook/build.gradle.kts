import javax.inject.Inject
import org.jetbrains.intellij.platform.gradle.IntelliJPlatformType

// The part of LSP4IJ which reads the cells of the IDE's notebook editor. The notebook API is public only since
// IntelliJ 2026.2, so this module compiles against 2026.2, whatever IDE the rest of the plugin is built against.
plugins {
    java
    id("org.jetbrains.intellij.platform.module")
}

repositories {
    mavenCentral()
    intellijPlatform {
        defaultRepositories()
    }
}

// The Notebook Files plugin, whose notebook API this module compiles against. As a plugin dependency of the
// intellijPlatform block, it would be installed in the sandbox of every IDE that the rest of the plugin runs and tests,
// older ones too, which can't read its classes. So only its jars are taken, for the compiler.
val notebookPlugin = configurations.create("notebookPlugin") {
    isCanBeConsumed = false
    isTransitive = false
}

// zipTree() of the build script, which the configuration cache can't store
interface ArchiveServices {
    @get:Inject
    val archives: ArchiveOperations
}

val extractNotebookPlugin = tasks.register<Sync>("extractNotebookPlugin") {
    val archives = objects.newInstance<ArchiveServices>().archives
    from(notebookPlugin.elements.map { zips -> zips.map { archives.zipTree(it) } })
    into(layout.buildDirectory.dir("notebookPlugin"))
}

dependencies {
    notebookPlugin("com.jetbrains.plugins:com.intellij.notebooks.core:262.8665.270@zip")
    compileOnly(fileTree(layout.buildDirectory.dir("notebookPlugin")) {
        include("**/lib/**/*.jar")
        builtBy(extractNotebookPlugin)
    })

    intellijPlatform {
        create(IntelliJPlatformType.IntellijIdea, "2026.2") {
            useInstaller = false
        }
    }
}

// The classes of IntelliJ 2026.2 are Java 25 classes, which only a Java 25 compiler reads
java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

// The interface of this module is loaded by every IDE that LSP4IJ runs on
tasks.withType<JavaCompile>().configureEach {
    options.release = 17
}

intellijPlatform {
    instrumentCode = false
}
