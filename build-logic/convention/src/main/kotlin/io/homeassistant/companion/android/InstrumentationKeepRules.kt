package io.homeassistant.companion.android

import com.android.build.api.artifact.ScopedArtifact
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import com.android.build.api.variant.ScopedArtifacts
import com.android.tools.r8.Diagnostic
import com.android.tools.r8.DiagnosticsHandler
import com.android.tools.r8.DiagnosticsLevel
import com.android.tools.r8.diagnostic.MissingDefinitionsDiagnostic
import com.android.tools.r8.tracereferences.TraceReferences
import com.android.tools.r8.tracereferences.TraceReferencesCommand
import com.android.tools.r8.tracereferences.TraceReferencesKeepRules
import org.gradle.api.DefaultTask
import org.gradle.api.Project
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.Directory
import org.gradle.api.file.RegularFile
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.CompileClasspath
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.register

private const val CLASS_FILE_EXTENSION = "class"

/**
 * Makes R8 keep what the instrumentation tests use from the app, for the variants built with
 * `-PtestBuildType=<minified build type>`.
 *
 * The test APK does not ship the classes it shares with the app (the app's own code but also
 * libraries like Kotlin or Compose) and resolves them from the app at runtime, while R8 shrinks
 * the app without seeing the tests. The generated rules keep what the tests reference.
 *
 * This is best effort: the tested app is not the shipped one. Keeping a member of a base class
 * or an interface also keeps all its overrides, and R8 then optimizes the rest differently, so
 * the tested app ends up with a few hundred more classes and a few thousand more members. Only
 * a test that does not instrument the app, like the E2E flows, exercises the shipped R8 output.
 */
internal fun Project.configureInstrumentationKeepRules() {
    extensions.configure<ApplicationAndroidComponentsExtension> {
        onVariants { variant ->
            val androidTest = variant.androidTest ?: return@onVariants
            if (!variant.isMinifyEnabled) return@onVariants

            val variantName = variant.name.replaceFirstChar { it.uppercase() }
            val keepRulesTask = tasks.register<GenerateInstrumentationKeepRulesTask>(
                "generate${variantName}InstrumentationKeepRules",
            ) {
                androidJars.from(sdkComponents.bootClasspath)
                keepRules.set(
                    layout.buildDirectory.file("intermediates/instrumentation_keep_rules/${variant.name}.pro"),
                )
            }
            androidTest.artifacts.forScope(ScopedArtifacts.Scope.ALL).use(keepRulesTask).toGet(
                ScopedArtifact.CLASSES,
                GenerateInstrumentationKeepRulesTask::testJars,
                GenerateInstrumentationKeepRulesTask::testDirectories,
            )
            variant.artifacts.forScope(ScopedArtifacts.Scope.ALL).use(keepRulesTask).toGet(
                ScopedArtifact.CLASSES,
                GenerateInstrumentationKeepRulesTask::appJars,
                GenerateInstrumentationKeepRulesTask::appDirectories,
            )
            variant.proguardFiles.add(keepRulesTask.flatMap { it.keepRules })
        }
    }
}

/**
 * Generates the R8 keep rules for everything the instrumentation test classes reference in the
 * app classes.
 */
@CacheableTask
internal abstract class GenerateInstrumentationKeepRulesTask : DefaultTask() {
    @get:Classpath
    abstract val testJars: ListProperty<RegularFile>

    @get:Classpath
    abstract val testDirectories: ListProperty<Directory>

    @get:Classpath
    abstract val appJars: ListProperty<RegularFile>

    @get:Classpath
    abstract val appDirectories: ListProperty<Directory>

    @get:CompileClasspath
    abstract val androidJars: ConfigurableFileCollection

    @get:OutputFile
    abstract val keepRules: RegularFileProperty

    @TaskAction
    fun generate() {
        val command = TraceReferencesCommand.builder(MissingDefinitionsTolerantHandler)
            .addLibraryFiles(androidJars.files.map { it.toPath() })
            .addSourceFiles(testJars.get().toPaths() + testDirectories.get().toClassFilePaths())
            .addTargetFiles(appJars.get().toPaths() + appDirectories.get().toClassFilePaths())
            .setConsumer(
                TraceReferencesKeepRules.builder()
                    .setAllowObfuscation(false)
                    .setOutputPath(keepRules.get().asFile.toPath())
                    .build(),
            )
            .build()
        TraceReferences.run(command)
    }

    private fun List<RegularFile>.toPaths() = map { it.asFile.toPath() }

    private fun List<Directory>.toClassFilePaths() = flatMap { directory ->
        directory.asFileTree.files.filter { it.extension == CLASS_FILE_EXTENSION }.map { it.toPath() }
    }
}

/**
 * The tests reference optional classes that neither APK ships (e.g. the support library
 * integration of LeakCanary); only what exists in the app can be kept, so those are not errors.
 */
private object MissingDefinitionsTolerantHandler : DiagnosticsHandler {
    override fun modifyDiagnosticsLevel(level: DiagnosticsLevel, diagnostic: Diagnostic): DiagnosticsLevel =
        if (diagnostic is MissingDefinitionsDiagnostic) DiagnosticsLevel.NONE else level
}
