import com.adarshr.gradle.testlogger.theme.ThemeType
import com.sun.management.OperatingSystemMXBean
import java.lang.management.ManagementFactory
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import javax.inject.Inject
import org.jetbrains.changelog.markdownToHTML
import org.jetbrains.intellij.platform.gradle.IntelliJPlatformType
import org.jetbrains.intellij.platform.gradle.tasks.VerifyPluginTask.FailureLevel.*
import org.jetbrains.intellij.platform.gradle.tasks.VerifyPluginTask.VerificationReportsFormats.*
import org.jetbrains.intellij.platform.gradle.TestFrameworkType
import org.jetbrains.intellij.platform.gradle.models.ProductRelease


fun properties(key: String) = providers.gradleProperty(key)
fun environment(key: String) = providers.environmentVariable(key)
fun prop(name: String): String {
    return properties(name).get()
}

plugins {
    java // Java support
    alias(libs.plugins.kotlin) // Kotlin support
    alias(libs.plugins.gradleIntelliJPlugin) // Gradle IntelliJ Plugin
    alias(libs.plugins.changelog) // Gradle Changelog Plugin
    alias(libs.plugins.testLogger) // Nice test logs
    alias(libs.plugins.kover) // Gradle Kover Plugin
    jacoco // Code coverage, off unless -Pjacoco=true
}

group = prop("pluginGroup")
version = prop("pluginVersion")


val platformVersion = prop("platformVersion")
val ideaVersionInt = when {
    // e.g. '20XY.Z', or a release with its patch number, such as '2026.2.5.1': XYZ
    platformVersion.matches(Regex("""20\d\d\.\d+(\.\d+)*""")) ->
        platformVersion.split(".").let { (it[0].substring(2) + it[1]).toInt() }
    // e.g. '2XY.ABCDE.12'
    else -> platformVersion.substringBefore(".").toInt()
}

// Configure project's dependencies
repositories {
    mavenLocal()
    // Not for JetBrains' artifacts, the IDE, its modules and plugins, and the JetBrains Runtime, which only the
    // repositories of the IntelliJ Platform have: Gradle would ask Maven Central for them first, and a refusal there,
    // as the "429 Too Many Requests" which Maven Central answers the shared addresses of the GitHub runners, fails the
    // build instead of going on to the repositories which have them
    mavenCentral {
        content {
            excludeGroupByRegex("""com\.jetbrains(\..+)?""")
        }
    }

    // IntelliJ Platform Gradle Plugin Repositories Extension - read more: https://plugins.jetbrains.com/docs/intellij/tools-intellij-platform-gradle-plugin-repositories-extension.html
    intellijPlatform {
        defaultRepositories()
    }
}

val lsp = configurations.dependencyScope("lsp")

// Dependencies are managed with Gradle version catalog - read more: https://docs.gradle.org/current/userguide/platforms.html#sub:version-catalog
dependencies {

    // IntelliJ Platform Gradle Plugin Dependencies Extension - read more: https://plugins.jetbrains.com/docs/intellij/tools-intellij-platform-gradle-plugin-dependencies-extension.html
    intellijPlatform {
        // Disabling the installer dependency since IntelliJ 253 (2025.3.x) and potentially other
        // early access/snapshot versions may lack direct installer packages in the artifact repositories.
        create(properties("platformType"), properties("platformVersion")) {
            useInstaller = false
        }

        // Plugin Dependencies. Uses `platformBundledPlugins` property from the gradle.properties file for bundled IntelliJ Platform plugins.
        bundledPlugins(properties("platformBundledPlugins").map { it.split(',').map(String::trim).filter(String::isNotEmpty) })

        // Plugin Dependencies. Uses `platformPlugins` property from the gradle.properties file for plugin from JetBrains Marketplace.
        plugins(properties("platformPlugins").map { it.split(',') })

        // Since 2025.2, JetBrains moved spellchecker in a new "intellij.spellchecker" module
        bundledModule("intellij.spellchecker")
        if (ideaVersionInt >= 262) {
            // Since 2026.2, the debugger API is in modules of its own, and the structure view in a plugin of its own,
            // whose ID is intellij.structureView.plugin in 2026.2, and com.intellij.structureView, with the former as an
            // alias, since 2026.3
            bundledModule("intellij.platform.debugger")
            bundledModule("intellij.platform.debugger.impl")
            bundledModule("intellij.platform.debugger.impl.shared")
            bundledModule("intellij.platform.debugger.impl.ui")
            bundledPlugin(if (ideaVersionInt >= 263) "com.intellij.structureView" else "intellij.structureView.plugin")
        }
        if (ideaVersionInt >= 263) {
            // Since 2026.3, the Problems view, whose Project Errors lists the errors of language servers, is a plugin of
            // its own
            bundledPlugin("com.intellij.problemsView")
        }

        pluginVerifier()
        zipSigner()
        testFramework(TestFrameworkType.Platform)
    }

    implementation(libs.lsp4j) {
        exclude(group = "org.eclipse.lsp4j", module="org.eclipse.lsp4j.jsonrpc")
    }
    implementation(libs.lsp4j.jsonrpc) {
        exclude(group = "com.google.code.gson", module = "gson")
    }
    implementation(libs.lsp4j.debug) {
        exclude(group = "org.eclipse.lsp4j", module = "org.eclipse.lsp4j.jsonrpc.debug")
    }
    implementation(libs.lsp4j.jsonrpc.debug) {
        exclude(group = "com.google.code.gson", module = "gson")
    }

    // The cells of the IDE's notebooks, read with the API of IntelliJ 2025.3: see notebook/build.gradle.kts
    intellijPlatform {
        pluginComposedModule(implementation(project(":notebook")))
    }

    implementation(libs.flexmark)
    implementation(libs.flexmark.ext.tables)
    implementation(libs.flexmark.ext.autolink)
    implementation(libs.flexmark.ext.gfm.strikethrough)

    testImplementation(libs.junit)
    // The versions of JUnit 5's Jupiter, Vintage and Platform launcher, which must match
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter.api)
    testRuntimeOnly("org.junit.jupiter:junit-jupiter-engine")
    testRuntimeOnly(libs.junit.vintage.engine)
    // Required for IntelliJ Platform 2026.1 to discover and run tests via JUnit Platform, and by HangingTestWatchdog,
    // a listener of the launcher
    testImplementation("org.junit.platform:junit-platform-launcher")
}

// Set the JDK version used by the toolchain to build the project (Java 21, and Java 25 for platform 2026.2 and later, whose
// classes are Java 25 classes). Output compatibility and API usage are restricted to Java 21 in the tasks below.
kotlin {
    jvmToolchain {
        languageVersion = JavaLanguageVersion.of(if (ideaVersionInt >= 262) 25 else 21)
    }
}

// Java 21, the version of the JetBrains Runtime of IntelliJ 2025.3, the oldest supported platform, so that the built
// plugin runs there even though the toolchain uses Java 25 for the platforms from 2026.2 on.
tasks.withType<JavaCompile>().configureEach {
    options.release.set(21)
    // Lists each use of a deprecated API, in the main and the test classes, instead of javac's one note per source set.
    // The uses of an API scheduled for removal are listed without it. Warnings don't fail the build. The other three
    // kinds list raw types, unchecked casts and redundant casts, which LSP4IJ has none of but those it can't avoid,
    // which it suppresses where they are. javac lists the first 100 warnings of a source set.
    options.compilerArgs.add("-Xlint:deprecation,rawtypes,unchecked,cast")
}

// Set Kotlin JVM language level to match Java compatibility. The API version must not exceed the Kotlin standard library
// that the oldest supported platform bundles (kotlin.stdlib.default.dependency=false), 2.2.20 in IntelliJ 2025.3. The
// language version, which can't be lower, is the same, so that a Kotlin compiler from 2.1 on reads the metadata of
// LSP4IJ's Kotlin classes.
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21)
        apiVersion.set(org.jetbrains.kotlin.gradle.dsl.KotlinVersion.KOTLIN_2_2)
        languageVersion.set(org.jetbrains.kotlin.gradle.dsl.KotlinVersion.KOTLIN_2_2)
    }
}

// Configure IntelliJ Platform Gradle Plugin - read more: https://plugins.jetbrains.com/docs/intellij/tools-intellij-platform-gradle-plugin-extension.html
intellijPlatform {
    // LSP4IJ has no GUI Designer forms, so instrumentation only added null checks for @NotNull to the classes. It goes
    // through Gradle's Ant integration (Task.getAnt()), which Gradle 9.9 deprecates and Gradle 10 removes
    // (JetBrains/intellij-platform-gradle-plugin#2294)
    instrumentCode = false

    // check builds the plugin, and so its searchable options, which start an IDE when the build cache hasn't got them.
    // The Test jobs of a pull request leave them out with -PbuildSearchableOptions=false, as no test reads them; every
    // other build has them, as on main, in the Build Plugin zip workflow and in releases.
    buildSearchableOptions = properties("buildSearchableOptions").map(String::toBooleanStrict).orElse(true)

    pluginConfiguration {
        name = properties("pluginName")

        // Extract the <!-- Plugin description --> section from README.md and provide for the plugin's manifest
        description = providers.fileContents(layout.projectDirectory.file("README.md")).asText.map {
            val start = "<!-- Plugin description -->"
            val end = "<!-- Plugin description end -->"
            with(it.lines()) {
                if (!containsAll(listOf(start, end))) {
                    throw GradleException("Plugin description section not found in README.md:\n$start ... $end")
                }
                subList(indexOf(start) + 1, indexOf(end))
                    .joinToString("\n")
                    .replace("](./docs/images/", "](https://raw.githubusercontent.com/redhat-developer/lsp4ij/main/docs/images/")
                    .replace("](./", "](https://github.com/redhat-developer/lsp4ij/blob/main/")
                    .let(::markdownToHTML)
            }
        }

        // Change notes are maintained in plugin.xml, not rendered from CHANGELOG.md by the Changelog plugin
        changeNotes = provider { null }

        ideaVersion {
            sinceBuild = properties("pluginSinceBuild")
            untilBuild = provider { null }
        }
    }

    signing {
        certificateChain = environment("CERTIFICATE_CHAIN")
        privateKey = environment("PRIVATE_KEY")
        password = environment("PRIVATE_KEY_PASSWORD")
    }

    publishing {
        token = environment("PUBLISH_TOKEN")
        channels = properties("channel").map { listOf(it) }
    }

    pluginVerification {
        // MISSING_DEPENDENCIES also fails for unavailable optional="true" dependencies; see https://youtrack.jetbrains.com/issue/MP-2974.
        // INTERNAL_API_USAGES, which the Marketplace reports as problems, fails here before a release does (#2792).
        failureLevel = listOf(INVALID_PLUGIN, COMPATIBILITY_PROBLEMS, INTERNAL_API_USAGES)
        verificationReportsFormats = listOf(MARKDOWN, PLAIN)
        // The references of the notebook module to the Notebook Files plugin, which some IDEs don't bundle
        ignoredProblemsFile = layout.projectDirectory.file("verifier-ignored-problems.txt")
        ides {
            // A pull request is verified against the IDEs that IJ.yml names, the oldest and the newest release, where
            // an API goes missing or is removed; main, against every release since the oldest, and the current EAP
            val verifiedIdes = providers.gradleProperty("verifiedIdes").orNull
            if (verifiedIdes != null) {
                verifiedIdes.split(',').map(String::trim).filter(String::isNotEmpty).forEach { version ->
                    create(IntelliJPlatformType.IntellijIdea, version)
                }
            } else {
                select {
                    types = listOf(IntelliJPlatformType.IntellijIdea)
                    // The latest release of each version, and the current EAP, so that an API that the coming
                    // version removes fails the verification before that version is released.
                    channels = listOf(ProductRelease.Channel.RELEASE, ProductRelease.Channel.EAP)
                    sinceBuild = properties("pluginSinceBuild") // From the minimum supported version
                }
            }
        }
    }
}

idea {
    module {
        isDownloadJavadoc = true
        isDownloadSources = true
    }
}

configurations {
    runtimeClasspath {
        exclude(group = "org.slf4j", module = "slf4j-api")
    }
}

testlogger {
    theme = ThemeType.STANDARD
    showExceptions = true
    showStackTraces = true
    showFullStackTraces = false
    showCauses = true
    slowThreshold = 2000
    showSummary = true
    showSimpleNames = false
    showPassed = true
    showSkipped = true
    showFailed = true
    showOnlySlow = false
    showStandardStreams = false
    showPassedStandardStreams = true
    showSkippedStandardStreams = true
    showFailedStandardStreams = true
    logLevel = LogLevel.LIFECYCLE
}

// Configure Gradle Changelog Plugin - read more: https://github.com/JetBrains/gradle-changelog-plugin
changelog {
    groups.empty()
    repositoryUrl = properties("pluginRepositoryUrl")
}

// Tests that need IntelliJ's JavaScript plugin. The sandbox of the other tests disables it (see prepareTestSandbox), so
// they run in testJavaScript, whose sandbox keeps it, and which check runs too. Of the IDEs the tests run on, only
// IntelliJ IDEA Ultimate
// (-PplatformType=IU, as on CI's 2026.3 leg) bundles the plugin; elsewhere the task is skipped.
val javaScriptPluginTests = "**/*JavaScriptPluginTest.class"
val bundlesJavaScriptPlugin = properties("platformType").get() == "IU"

intellijPlatformTesting {
    testIde {
        register("testJavaScript") {
            testFramework(TestFrameworkType.Platform)
            task {
                description = "Runs the tests that need the JavaScript plugin (*JavaScriptPluginTest), with -PplatformType=IU."
                group = LifecycleBasePlugin.VERIFICATION_GROUP
                // Gradle gives the classes and the classpath of the test source set to the test task only. Of those, the
                // IntelliJ Platform Gradle Plugin gives this task only the classes of instrumentTestCode, which
                // instrumentCode = false leaves empty. As for test, the main classes and their dependencies come from the
                // plugin in the sandbox, so they are left out of the test runtime classpath that is added here.
                val testSourceSet = sourceSets.test.get()
                testClassesDirs = testSourceSet.output.classesDirs
                classpath += testSourceSet.runtimeClasspath - sourceSets.main.get().runtimeClasspath
                include(javaScriptPluginTests)
                // Local copies: the configuration cache can't store a reference to the build script
                val bundlesPlugin = bundlesJavaScriptPlugin
                val testPattern = javaScriptPluginTests
                onlyIf("the IDE bundles the JavaScript plugin (-PplatformType=IU)") { bundlesPlugin }
                // Gradle skips a test task that finds no test class as NO-SOURCE, and the build passes. Checked before
                // that, and only where the tests are to run, this fails the build instead.
                onlyIf("testJavaScript finds a $testPattern") { task ->
                    val testTask = task as Test
                    if (testTask.candidateClassFiles.isEmpty) {
                        throw GradleException("${task.path} finds no $testPattern in ${testTask.testClassesDirs.files}")
                    }
                    true
                }
            }
        }
    }
}

// Tests which read the cells of a notebook with the IDE's own API (*NotebookPluginTest). Notebook Files and Jupyter are
// bundled with IntelliJ IDEA 2025.3 as IU, and not with Community, so testNotebook has an IDE of its own, whatever
// platformVersion says. check doesn't run it: it starts another IDE, which has a CI job of its own.
// -PnotebookTestVersion=<version> runs it on another IDE. From 2026.2 on, the two plugins aren't bundled and come from
// the Marketplace, in the version that fits the IDE.
val notebookPluginTests = "**/*NotebookPluginTest.class"
val notebookTestVersion = providers.gradleProperty("notebookTestVersion").getOrElse("2025.3")
val bundlesNotebookPlugins = listOf("2025.3", "253", "2026.1", "261").any { notebookTestVersion.startsWith(it) }

intellijPlatformTesting.testIde.register("testNotebook") {
    type = IntelliJPlatformType.IntellijIdea
    version = notebookTestVersion
    useInstaller = false
    testFramework(TestFrameworkType.Platform)
    if (!bundlesNotebookPlugins) {
        plugins {
            compatiblePlugin("com.intellij.notebooks.core")
            compatiblePlugin("intellij.jupyter")
        }
    }
    task {
        description = "Runs the tests that read notebooks with the IDE's API (*NotebookPluginTest), on IU 2025.3 by default."
        group = LifecycleBasePlugin.VERIFICATION_GROUP
        val testSourceSet = sourceSets.test.get()
        testClassesDirs = testSourceSet.output.classesDirs
        classpath += testSourceSet.runtimeClasspath - sourceSets.main.get().runtimeClasspath
        include(notebookPluginTests)
        // Gradle skips a test task that finds no test class as NO-SOURCE, and the build passes
        val testPattern = notebookPluginTests
        onlyIf("testNotebook finds a $testPattern") { task ->
            val testTask = task as Test
            if (testTask.candidateClassFiles.isEmpty) {
                throw GradleException("${task.path} finds no $testPattern in ${testTask.testClassesDirs.files}")
            }
            true
        }
    }
}

// ./gradlew updateTemplateVersions, after a change of a template: sets the lastChanged of each template.json whose values
// changed to this version of LSP4IJ, so that the servers created from it are offered the update, and writes the hashes
// of the values of the templates to src/test/resources/templates/template-hashes.properties (#2589). It runs only
// BundledTemplateHashesTest, which fails in test when a template changed without it, and which writes instead of
// failing here. -PtemplateChangeNotifies=false writes the hashes only, for a change which the users needn't get, as a
// fixed typo. The hashes are computed by the plugin's own code, from the templates of the plugin in the sandbox.
val templateHashesTest = "**/BundledTemplateHashesTest.class"
// The version of LSP4IJ which the next release has, and the changed templates get
val templateVersion = prop("pluginVersion").removeSuffix("-SNAPSHOT")
val templateChangeNotifies = providers.gradleProperty("templateChangeNotifies").getOrElse("true")

intellijPlatformTesting.testIde.register("updateTemplateVersions") {
    testFramework(TestFrameworkType.Platform)
    task {
        description = "Sets lastChanged in the changed templates and writes their hashes; -PtemplateChangeNotifies=false writes the hashes only."
        group = LifecycleBasePlugin.BUILD_GROUP
        // As for testJavaScript: the main classes come from the plugin in the sandbox
        val testSourceSet = sourceSets.test.get()
        testClassesDirs = testSourceSet.output.classesDirs
        classpath += testSourceSet.runtimeClasspath - sourceSets.main.get().runtimeClasspath
        include(templateHashesTest)
        val report = layout.buildDirectory.file("tmp/updateTemplateVersions/report.txt")
        systemProperty("lsp4ij.templates.update", "true")
        systemProperty("lsp4ij.templates.version", templateVersion)
        systemProperty("lsp4ij.templates.notifies", templateChangeNotifies)
        systemProperty("lsp4ij.templates.report", report.get().asFile.absolutePath)
        // It writes the sources, which are no output of the task: it runs each time, and never comes from the cache
        outputs.upToDateWhen { false }
        outputs.cacheIf("it writes the sources") { false }
        doFirst {
            report.get().asFile.delete()
        }
        doLast {
            val changes = report.get().asFile
            logger.lifecycle(if (changes.exists()) changes.readText().trimEnd() else "$path wrote no report")
        }
    }
}

/**
 * How many test JVMs a test task runs at once when -PtestForks doesn't say: half the CPUs, rounded up, since a test JVM
 * keeps more than one CPU busy, and no more than the memory holds, at 3 GB a JVM once 4 GB are left to Gradle and the OS.
 * A test JVM gets the -Xmx2048m and -XX:ReservedCodeCacheSize=512m of the IDE's vmoptions, and takes up to about 3 GB
 * with its metaspace and native memory. That makes 5 on a Mac with 10 CPUs and 64 GB, 2 on GitHub's Linux and Windows
 * runners (4 CPUs, 16 GB), and 1 on its macOS runner (3 CPUs, 7 GB). As a ValueSource, it's computed again when the build
 * reuses its configuration cache, as on another machine.
 */
abstract class MachineTestForks : ValueSource<Int, ValueSourceParameters.None> {
    override fun obtain(): Int {
        val byCpus = (Runtime.getRuntime().availableProcessors() + 1) / 2
        val memoryMb = (ManagementFactory.getOperatingSystemMXBean() as? OperatingSystemMXBean)?.totalMemorySize?.div(1024 * 1024)
        val byMemory = memoryMb?.let { ((it - 4096) / 3072).toInt() } ?: byCpus
        return byCpus.coerceAtMost(byMemory).coerceAtLeast(1)
    }
}

/**
 * Empties the system directories of the test sandboxes, which hold the VFS of the test IDEs, when the plugin's resources
 * have changed since it last ran (#2362). The VFS keeps what it has read of the plugin JAR from one test run to the
 * next, and nothing refreshes the JAR when the tests start, so after a template changes, a test reads the folders of the
 * old one: it lists a file that the JAR no longer has, or misses one that it has. The IntelliJ Platform Gradle Plugin
 * keeps the sandboxes outside the build directory, so clean doesn't delete them; it deletes the marker file of this
 * task, which runs after it. The directory of a sandbox slot whose lock a test JVM holds (TestForkSandbox) is left,
 * and the task runs again before the next test task.
 */
abstract class DeleteTestSystemDirectories : DefaultTask() {

    init {
        // A run that left a directory, whose slot a test JVM held, deletes its marker file, so that the next one runs
        outputs.upToDateWhen { (it as DeleteTestSystemDirectories).marker.get().asFile.exists() }
    }

    /** When they change, the next test run starts with an empty VFS. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val resources: ConfigurableFileCollection

    /** A sandbox for each IDE the tests have run on, each with the system directories of its slots. */
    @get:Internal
    abstract val sandboxContainer: DirectoryProperty

    /** Lists the directories that the task emptied when it last ran. */
    @get:OutputFile
    abstract val marker: RegularFileProperty

    @get:Inject
    abstract val fileSystem: FileSystemOperations

    @TaskAction
    fun deleteSystemDirectories() {
        // system-test for slot 1, and system-test-<k> for slot k
        val systemDirectory = Regex("(system-test)(?:-(\\d+))?")
        val container = sandboxContainer.get().asFile.toPath()
        val systems = if (Files.isDirectory(container)) {
            Files.walk(container, 3).use { paths ->
                paths.filter { Files.isDirectory(it) && systemDirectory.matches(it.fileName.toString()) }.toList()
            }
        } else {
            emptyList()
        }
        val (emptied, left) = systems.partition { system ->
            val (base, slot) = systemDirectory.matchEntire(system.fileName.toString())!!.destructured
            emptyUnlessHeld(system, system.resolveSibling("$base-slot${slot.ifEmpty { "1" }}.lock"))
        }
        val markerFile = marker.get().asFile
        if (left.isEmpty()) {
            markerFile.writeText(emptied.joinToString("") { "${container.relativize(it)}\n" })
        } else {
            markerFile.delete()
        }
    }

    /**
     * Deletes what the system directory holds under the lock of its slot, so that no test JVM takes the slot
     * meanwhile, or returns false if a test JVM holds it. The lock file is created if no test JVM has taken the slot
     * yet. The directory itself stays: the IntelliJ Platform Gradle Plugin gives a test JVM -Didea.system.path only
     * when the directory exists, and prepareTestSandbox, which creates it, may run before this task. Without the
     * property, the test JVMs of parallel forks would fail to start, as TestForkSandbox would find no system directory
     * to give each its own, and a single test JVM would use IntelliJ's default system directory. Nor is the directory
     * deleted and created again, which Windows refuses while another process, such as Windows Search or a virus
     * scanner, has it open.
     */
    private fun emptyUnlessHeld(system: Path, slotLock: Path): Boolean {
        FileChannel.open(slotLock, StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
            val lock = channel.tryLock()
            if (lock == null) {
                logger.lifecycle("$path leaves $system, whose sandbox slot a test JVM holds: its VFS may be stale")
                return false
            }
            lock.use { Files.list(system).use { contents -> fileSystem.delete { delete(contents.toList()) } } }
        }
        return true
    }
}

val deleteTestSystemDirectories = tasks.register<DeleteTestSystemDirectories>("deleteTestSystemDirectories") {
    description = "Empties the system directories of the test sandboxes, with their VFS, when the plugin's resources change."
    resources.from(sourceSets.main.map { it.resources })
    sandboxContainer = intellijPlatform.sandboxContainer
    marker = layout.buildDirectory.file("tmp/$name/deleted.txt")
}

// With more than one fork, TestForkSandbox gives each test JVM a sandbox of its own
val testForks = properties("testForks")
    .map { it.toIntOrNull()?.takeIf { forks -> forks >= 1 } ?: throw GradleException("-PtestForks=$it is no number of test JVMs, 1 or more") }
    .orElse(providers.of(MachineTestForks::class) {})
    .get()

// JaCoCo measures the coverage too, and makes its report in check, only with -Pjacoco=true: nothing reads that report, as
// Codecov gets Kover's (#2269)
val jacocoEnabled = properties("jacoco").map(String::toBooleanStrict).orElse(false).get()

tasks.withType<Test>().configureEach {
    extensions.configure<JacocoTaskExtension> {
        isEnabled = jacocoEnabled
        // IntelliJ's class loader gives the plugin's classes no location, and JaCoCo leaves such classes out by default
        isIncludeNoLocationClasses = true
        excludes = listOf("jdk.internal.*")
    }
    // UiTextBundleUsageTest uses this path to read production Java call sites and bundle properties.
    systemProperty("lsp4ij.sourceRoot", layout.projectDirectory.dir("src/main").asFile.absolutePath)
    dependsOn(deleteTestSystemDirectories)
    useJUnitPlatform()
    environment("GRADLE_RELEASE_REPOSITORY","https://services.gradle.org/distributions")
    systemProperty("idea.log.leaked.projects.in.tests", "false")
    systemProperty( "idea.maven.test.mirror", "https://repo1.maven.org/maven2")
    // Since 2026.3, IntelliJ writes <pid>-ide-instance.json, which tells external tools about a running IDE, to the
    // user's own JetBrains data directory (PathManager.getCommonDataPath()/discovery) each time a project opens or
    // closes. It also deletes the stale files of other IDEs there. The write on a close is launched and not awaited,
    // so the thread leak check of a test that closes its project can find it still running. The tests need none of
    // it. The property, misspelled as in IntelliJ, has no effect on older versions.
    systemProperty("jetbrains.ide.builtin.descovery.enabled", "false")
    // A project that closes cancels its coroutines, and by default waits for them only while it dispatches the events
    // already queued: a coroutine scope that ends later, on another thread, disposes what it holds after the close.
    // IntelliJ 2026.3's debugger frontend adds a BreakpointPromoterEditorListener to the editors' multicaster once its
    // asynchronous initialization ends, on a slow runner after the test fixture has listed the listeners, and removes
    // it once the scope of its project service has ended: the listener leak check that follows the close of a test's
    // project can find it still there. With this registry value, the close waits until the project's coroutines end.
    // Not on IntelliJ 2026.2: once the scope of its project is cancelled, its yFiles cache cleaner
    // (intellij.platform.graph.impl) cleans up on Dispatchers.UI without ModalityState.any(), which the close, waiting
    // on the EDT in a modal progress, never runs, so the close waits for good. 2026.3 cleans up with ModalityState.any().
    if (ideaVersionInt != 262) {
        systemProperty("ide.await.project.scope.completion", "true")
    }
    maxParallelForks = testForks
    if (testForks > 1) {
        systemProperty("lsp4ij.test.forks", testForks)
        systemProperty("junit.platform.launcher.interceptors.enabled", "true")
    }
    // Local copy: the configuration cache can't store a reference to the build script
    val jvms = if (testForks == 1) "1 test JVM" else "up to $testForks test JVMs at once"
    doFirst {
        logger.lifecycle("$path runs its test classes in $jvms (-PtestForks=<n> sets how many)")
    }
}

// Configure Gradle Kover Plugin - read more: https://github.com/Kotlin/kotlinx-kover#configuration
kover {
    // check writes the coverage report, which would run every instrumented test task, testNotebook too, and
    // updateTemplateVersions, which writes the templates and their hashes when a template changed (#2589)
    currentProject {
        instrumentation {
            // -Pcoverage=false runs the tests without Kover's agent, as the CI jobs whose coverage nothing reads
            disabledForAll = properties("coverage").map { !it.toBooleanStrict() }.orElse(false)
            disabledForTestTasks.add("testNotebook")
            disabledForTestTasks.add("updateTemplateVersions")
        }
    }
    reports {
        total {
            xml {
                onCheck = true
            }
        }
    }
}

tasks {
    wrapper {
        // No gradleVersion: ./gradlew wrapper keeps the version which runs it, that of gradle-wrapper.properties, which
        // Dependabot updates; ./gradlew wrapper --gradle-version <v> --gradle-distribution-sha256-sum <sha> upgrades it
        // The default of 10 seconds is at times too short for a CI runner to download the distribution
        networkTimeout = 60_000
        // A download of the distribution that fails, as on a CI runner, is tried again after 1, 2 and 4 seconds
        retries = 3
        retryBackOffMs = 1_000
    }

    clean {
        // Once it deleted the marker file of deleteTestSystemDirectories
        finalizedBy(deleteTestSystemDirectories)
    }

    prepareTestSandbox {
        // The tests load every plugin bundled with the IDE they run on. IntelliJ IDEA Ultimate and the unified IntelliJ
        // IDEA, such as 2026.3, bundle plugins for JavaScript and CSS, which take over the .js, .ts and .css files of
        // the tests that IntelliJ IDEA Community leaves to LSP4IJ. Community has neither plugin, so there, this changes
        // nothing.
        disabledPlugins.addAll("JavaScript", "com.intellij.css")
    }

    test {
        // They run in testJavaScript, with the JavaScript plugin
        exclude(javaScriptPluginTests)
        // They run in testNotebook, on an IDE with the notebook plugins
        exclude(notebookPluginTests)
        // BundledTemplateDocsLinkTest checks that the pages which the templates link exist: the tests run again when a page
        // is added, renamed or removed, not when its text changes
        inputs.property("templateDocsPages", fileTree("docs") { include("user-defined-ls/*.md", "dap/user-defined-dap/*.md") }
            .files.map { it.relativeTo(projectDir).invariantSeparatorsPath }.sorted())
        // -PtestShard=<k>/<n> runs only the k-th of n parts of the test classes, so that CI can run them in n jobs on a
        // runner that holds only one test JVM. A class belongs to the part that the hash of its name gives, with its
        // nested classes, so the parts divide the classes without a list to keep up to date, and about evenly.
        properties("testShard").orNull?.let { shard ->
            val (part, parts) = shard.split("/").mapNotNull(String::toIntOrNull).takeIf { it.size == 2 }
                ?.takeIf { (k, n) -> k in 1..n }
                ?: throw GradleException("-PtestShard=$shard is no <k>/<n> with k from 1 to n")
            exclude { element ->
                !element.isDirectory && element.path.endsWith(".class")
                        && Math.floorMod(element.path.substringBefore('$').removeSuffix(".class").hashCode(), parts) != part - 1
            }
            doFirst {
                logger.lifecycle("$path runs part $part of $parts of the test classes (-PtestShard=$shard)")
            }
        }
    }

    runIde {
        // Improved hotswap for the IDE's JVM
        jvmArgs("-XX:+AllowEnhancedClassRedefinition", "-XX:HotswapAgent=fatjar")
    }

    publishPlugin {
        // The IntelliJ Platform Gradle Plugin makes publishing run patchChangelog, which creates an empty CHANGELOG.md;
        // change notes are maintained in plugin.xml
        setDependsOn(dependsOn - "patchChangelog")
    }

    jacocoTestReport {
        reports {
            xml.required = true
            html.required = true
        }
    }

    check {
        // Kover makes check run it only while it measures the coverage (see kover)
        dependsOn("testJavaScript")
        if (jacocoEnabled) {
            dependsOn(jacocoTestReport)
        }
    }

    register<JavaExec>("auditInstallerDownloads") {
        description = "Audits bundled LSP and DAP installer download lookups and fallback URLs without installing servers."
        group = LifecycleBasePlugin.VERIFICATION_GROUP
        dependsOn(testClasses)
        classpath = sourceSets.test.get().runtimeClasspath + sourceSets.test.get().compileClasspath
        mainClass = "com.redhat.devtools.lsp4ij.installation.audit.InstallerDownloadAuditMain"
        val jsonReport = layout.buildDirectory.file("reports/installer-download-audit/report.json")
        val markdownReport = layout.buildDirectory.file("reports/installer-download-audit/summary.md")
        val failOnOutdated = providers.gradleProperty("failOnOutdated").getOrElse("false").toBoolean()
        args(
            "--templates-dir", layout.projectDirectory.dir("src/main/resources/templates").asFile.absolutePath,
            "--json-report", jsonReport.get().asFile.absolutePath,
            "--markdown-report", markdownReport.get().asFile.absolutePath
        )
        if (failOnOutdated) {
            args("--fail-on-outdated")
        }
        outputs.upToDateWhen { false }
    }
}
