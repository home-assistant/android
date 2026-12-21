import com.android.build.api.dsl.ApplicationExtension
import io.homeassistant.companion.android.configureInstrumentationKeepRules
import io.homeassistant.companion.android.flagProperty
import io.homeassistant.companion.android.getPluginId
import io.homeassistant.companion.android.stringProperty
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.apply
import org.gradle.kotlin.dsl.configure

private const val APPLICATION_ID = "io.homeassistant.companion.android"
private const val BUILD_TYPE_DEBUG = "debug"
private const val BUILD_TYPE_RELEASE = "release"

/**
 * A convention plugin that applies common configurations to Android application modules.
 * This centralizes configuration, preventing duplication across multiple modules.
 *
 * This plugin applies several Gradle plugins that are commonly used in all application modules,
 * including the [AndroidCommonConventionPlugin].
 *
 * After applying this plugin, the configured values can be overridden if necessary. However,
 * if extensive overrides are required, it may indicate that the configuration should be moved
 * out of this convention plugin.
 *
 * The application's `versionCode` can be set via the `VERSION_CODE` environment variable.
 *
 * The `extraResDir` Gradle property adds a resource directory that overrides the resources of
 * `main`. The E2E workflow uses it to build in the trust anchor of its per-run mTLS CA
 * (see `.github/e2e/mtls/`); a build without the property is unchanged.
 *
 * The `testBuildType` Gradle property selects the build type the instrumentation tests run
 * against (`debug` by default). With `release` the tests run against an R8 output that also
 * keeps what the tests use from the app, so it is only close to the shipped one
 * (see [configureInstrumentationKeepRules]).
 *
 * A `release` signing configuration is automatically created. The keystore information can be
 * provided through the following environment variables:
 * - `KEYSTORE_PATH`: The path to the keystore file.
 * - `KEYSTORE_PASSWORD`: The password for the keystore.
 * - `KEYSTORE_ALIAS`: The alias for the key within the keystore.
 * - `KEYSTORE_ALIAS_PASSWORD`: The password for the key alias.
 */
class AndroidApplicationConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        with(target) {
            apply(plugin = libs.plugins.android.application.getPluginId())
            apply(plugin = libs.plugins.ksp.getPluginId())
            apply(plugin = libs.plugins.hilt.getPluginId())
            apply(plugin = libs.plugins.aboutlibraries.getPluginId())
            apply(plugin = libs.plugins.google.services.getPluginId())
            AndroidCommonConventionPlugin().apply(target)
            AndroidComposeConventionPlugin().apply(target)

            extensions.configure<ApplicationExtension> {
                namespace = APPLICATION_ID

                defaultConfig {
                    applicationId = APPLICATION_ID
                    targetSdk = libs.versions.androidSdk.target.get().toInt()

                    versionName = project.version.toString()
                    versionCode = System.getenv("VERSION_CODE")?.toIntOrNull() ?: 1

                    buildConfigField("Boolean", "NO_STRICT_MODE", flagProperty("noStrictMode").toString())
                }

                buildFeatures {
                    viewBinding = true
                }

                testBuildType = stringProperty("testBuildType") ?: BUILD_TYPE_DEBUG

                signingConfigs {
                    create("release") {
                        storeFile = file(System.getenv("KEYSTORE_PATH") ?: "release_keystore.keystore")
                        storePassword = System.getenv("KEYSTORE_PASSWORD") ?: ""
                        keyAlias = System.getenv("KEYSTORE_ALIAS") ?: ""
                        keyPassword = System.getenv("KEYSTORE_ALIAS_PASSWORD") ?: ""
                        enableV1Signing = true
                        enableV2Signing = true
                    }
                }

                buildTypes {
                    named(BUILD_TYPE_DEBUG).configure {
                        applicationIdSuffix = ".debug"
                    }
                    named(BUILD_TYPE_RELEASE).configure {
                        isDebuggable = false
                        isJniDebuggable = false
                        signingConfig = signingConfigs.getByName("release")
                        optimization {
                            enable = true
                        }
                        proguardFiles(
                            rootProject.file(".r8/apps.pro"),
                            "proguard-rules.pro",
                        )
                        testProguardFile(rootProject.file(".r8/instrumentation-apk.pro"))
                    }
                }

                addExtraResDir(target)
            }

            configureInstrumentationKeepRules()
        }
    }

    /**
     * Goes on the build type source sets since a second directory on `main` would be a duplicate
     * resource rather than an override.
     */
    private fun ApplicationExtension.addExtraResDir(project: Project) {
        val dir = project.stringProperty("extraResDir") ?: return
        listOf(BUILD_TYPE_DEBUG, BUILD_TYPE_RELEASE).forEach { buildType ->
            sourceSets.getByName(buildType).res.directories += project.file(dir).path
        }
    }
}
