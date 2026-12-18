import com.android.build.api.dsl.ApplicationExtension
import com.google.devtools.ksp.gradle.KspExtension
import io.homeassistant.companion.android.androidConfig
import io.homeassistant.companion.android.getPluginId
import java.io.File
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.tasks.testing.Test
import org.gradle.kotlin.dsl.apply
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.dependencies
import org.gradle.kotlin.dsl.withType
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

/**
 * A convention plugin that applies common configurations to Android modules (Application and Library).
 * This centralizes configuration, preventing duplication across multiple modules.
 *
 * This plugin applies several Gradle plugins that are commonly used in all android modules.
 *
 * After applying this plugin, the configured values can be overridden if necessary. However,
 * if extensive overrides are required, it may indicate that the configuration should be moved
 * out of this convention plugin.
 *
 */
class AndroidCommonConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        with(target) {
            apply(plugin = libs.plugins.kotlin.serialization.getPluginId())
            apply(plugin = libs.plugins.ksp.getPluginId())
            apply(plugin = libs.plugins.hilt.getPluginId())

            // The provides-sensor KSP processor names its generated object per module via this arg.
            // Set here so every module applying the processor (`:common`, `:app`, `:wear`, ...) gets a
            // unique suffix without per-module boilerplate. `:automotive` overrides it to "app" because
            // it reuses `:app` sources referencing the "app"-suffixed object. Modules that don't depend
            // on the processor simply ignore this arg, so setting it unconditionally is a no-op for them.
            extensions.configure<KspExtension> {
                arg("providesSensorModuleSuffix", project.name)
            }

            // We create a resources directory to put `robolectric.properties` and set the SDK version
            // inspired from https://github.com/PaulWoitaschek/Voice/commit/55505083dd3c3ecfe7b28192d7e9664ebb066399
            // More info https://github.com/robolectric/robolectric/issues/10103
            val testResourcesDir = file("build/generated/testResources").apply { mkdirs() }

            androidConfig {
                val mainSdkVersion = libs.versions.androidSdk.compile.get().substringBefore(".").toInt()
                val minorSdkVersion = libs.versions.androidSdk.compile.get().substringAfter(".", "0").toInt()
                compileSdk = mainSdkVersion
                compileSdkMinor = minorSdkVersion

                with(defaultConfig) {
                    minSdk = libs.versions.androidSdk.min.get().toInt()
                    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
                    val requestedAbis = project.findProperty("abis")
                        ?.toString()
                        ?.split(",")
                        ?.map { it.trim() }
                        ?.filter { it.isNotEmpty() }
                        .orEmpty()
                    if (requestedAbis.isNotEmpty()) {
                        ndk {
                            abiFilters.clear()
                            abiFilters.addAll(requestedAbis)
                        }
                    }
                }

                buildFeatures.buildConfig = true

                with(compileOptions) {
                    sourceCompatibility(libs.versions.javaVersion.get())
                    targetCompatibility(libs.versions.javaVersion.get())
                    isCoreLibraryDesugaringEnabled = true
                }

                tasks.withType<KotlinCompile>().configureEach {
                    compilerOptions {
                        jvmTarget.set(JvmTarget.fromTarget(libs.versions.javaVersion.get()))
                    }
                }

                with(testOptions) {
                    unitTests {
                        isReturnDefaultValues = true
                        isIncludeAndroidResources = true
                        all {
                            // https://robolectric.org/getting-started/#running-with-java-17-and-higher
                            // the JVM requires --add-opens flags so that Robolectric can access internal
                            // OpenJDK classes and APIs (java.lang, java.io, jdk.internal.access, etc.)
                            it.jvmArgs(
                                "--add-opens=java.base/java.lang=ALL-UNNAMED",
                                "--add-opens=java.base/java.util=ALL-UNNAMED",
                                "--add-opens=java.base/java.io=ALL-UNNAMED",
                                "--add-opens=java.base/java.net=ALL-UNNAMED",
                                "--add-opens=java.base/java.security=ALL-UNNAMED",
                                "--add-opens=java.base/java.text=ALL-UNNAMED",
                                "--add-opens=java.base/jdk.internal.access=ALL-UNNAMED",
                                "--add-opens=java.desktop/java.awt.font=ALL-UNNAMED",
                                "--add-opens=jdk.compiler/com.sun.tools.javac.api=ALL-UNNAMED",
                            )
                        }
                    }
                }

                with(sourceSets) {
                    named("test") {
                        resources.directories += testResourcesDir.path
                    }
                }

                tasks.withType<Test> {
                    useJUnitPlatform()
                    // Tests run in a forked JVM that does not inherit `org.gradle.jvmargs` and defaults to
                    // 512m. The `:app` suite retains about 1.1g of live heap by the end of the run.
                    maxHeapSize = "2g"
                }

                with(lint) {
                    checkReleaseBuilds = false
                    // Lint task should fail if there are issues so the CI doesn't allow addition of lint issue.
                    abortOnError = true
                    // This is an aggressive settings but it helps keeping the code base out of warnings
                    warningsAsErrors = true
                    // We need to disable MissingTranslation since we use localize and the translation might comes later
                    disable += "MissingTranslation"
                    // This report is used by Github Actions to parse the new issues and report them into the PR.
                    sarifReport = true
                    // Sometimes we need to bypass lint issues we use this file to keep track of them.
                    baseline = file("lint-baseline.xml")
                    // We already have renovate for this
                    checkDependencies = false
                    disable += listOf(
                        "GradleDependency",
                        "AndroidGradlePluginVersion",
                    )
                    // Since we use baseline we should not have full path in the files
                    absolutePaths = false

                    // Update some rules issue level
                    error += "LogNotTimber"
                }

                dependencies {
                    "lintChecks"(project(":lint"))

                    "coreLibraryDesugaring"(libs.tools.desugar.jdk)

                    "ksp"(libs.kotlin.metadata.jvm)

                    "implementation"(libs.timber)
                    "implementation"(libs.kotlinx.serialization.json)

                    "implementation"(libs.guava)

                    "ksp"(libs.hilt.android.compiler)
                    "kspTest"(libs.hilt.android.compiler)
                    "implementation"(libs.hilt.android)

                    "implementation"(libs.core.ktx)

                    "testCompileOnly"(libs.junit.platform.launcher)
                    "testRuntimeOnly"(libs.junit.platform.launcher)

                    "testImplementation"(platform(libs.junit.bom))
                    "testImplementation"(libs.kotlinx.coroutines.test)
                    "testImplementation"(libs.junit.jupiter)
                    "testImplementation"(libs.junit.vintage.engine)
                    "testImplementation"(libs.mockk)
                    "testImplementation"(libs.robolectric)
                    "testImplementation"(libs.turbine)
                    "testImplementation"(libs.hilt.android.testing)
                    "testImplementation"(libs.classgraph)
                    "testImplementation"(libs.androidx.test.espresso.core)

                    "testImplementation"(project(":testing-unit"))

                    if (this@androidConfig is ApplicationExtension) {
                        val noLeakCanary = project.findProperty("noLeakCanary")?.toString()?.ifEmpty { "true" }
                            ?.toBoolean() ?: false

                        if (!noLeakCanary) {
                            "debugImplementation"(libs.leakcanary.android)
                        }
                    }
                }
            }

            File(testResourcesDir, "robolectric.properties").apply {
                val sdkVersion = libs.versions.robolectric.target.sdk.get().toInt()
                writeText("sdk=$sdkVersion")
            }
        }
    }
}
