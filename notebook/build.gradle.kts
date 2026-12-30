import javax.inject.Inject
import org.jetbrains.intellij.platform.gradle.IntelliJPlatformType

// The part of LSP4IJ which reads the cells of the IDE's notebook editor. This module compiles against
// IntelliJ 2025.3, whatever IDE the rest of the plugin is built against.
plugins {
    java
    id("org.jetbrains.intellij.platform.module")
}

repositories {
    // Not for JetBrains' artifacts, the IDE, its modules and plugins, and the JetBrains Runtime, which only the
    // repositories of the IntelliJ Platform have: Gradle would ask Maven Central for them first, and a refusal there,
    // as the "429 Too Many Requests" which Maven Central answers the shared addresses of the GitHub runners, fails the
    // build instead of going on to the repositories which have them
    mavenCentral {
        content {
            excludeGroupByRegex("""com\.jetbrains(\..+)?""")
        }
    }
    intellijPlatform {
        defaultRepositories()
    }
}

// The Notebook Files plugin, whose notebook API this module compiles against. As a plugin dependency of the
// intellijPlatform block, it would be installed in the sandbox of every IDE that the rest of the plugin runs and tests,
// whose own Notebook Files plugin may be another version, or missing. So only its jars are taken, for the compiler.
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
    notebookPlugin("com.jetbrains.plugins:com.intellij.notebooks.core:253.28294.337@zip")
    compileOnly(fileTree(layout.buildDirectory.dir("notebookPlugin")) {
        include("**/lib/**/*.jar")
        builtBy(extractNotebookPlugin)
    })

    intellijPlatform {
        create(IntelliJPlatformType.IntellijIdea, "2025.3") {
            useInstaller = false
        }
    }
}

// The classes of IntelliJ 2025.3 are Java 21 classes
java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

// Java 21, as the rest of the plugin: the interface of this module is loaded by every IDE that LSP4IJ runs on, from
// IntelliJ 2025.3. The build lists the same warnings as for the rest of the plugin
tasks.withType<JavaCompile>().configureEach {
    options.release = 21
    options.compilerArgs.addAll(listOf("-Xlint:deprecation,rawtypes,unchecked,cast", "-Xmaxwarns", "1000"))
}

intellijPlatform {
    instrumentCode = false
}
