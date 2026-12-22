package io.homeassistant.companion.android

import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.dsl.CommonExtension
import com.android.build.api.dsl.LibraryExtension
import org.gradle.api.Project
import org.gradle.api.provider.Provider
import org.gradle.kotlin.dsl.configure
import org.gradle.plugin.use.PluginDependency

internal fun Provider<PluginDependency>.getPluginId(): String {
    return get().pluginId
}

internal fun Project.androidConfig(block: CommonExtension.() -> Unit) {
    when (extensions.findByName("android")) {
        is LibraryExtension -> extensions.configure<LibraryExtension> {
            block()
        }
        is ApplicationExtension -> extensions.configure<ApplicationExtension> {
            block()
        }
    }
}

/**
 * Value of the Gradle property [name] (`-Pname=value`), or `null` when it is not set or blank.
 */
internal fun Project.stringProperty(name: String): String? = findProperty(name)?.toString()?.takeIf { it.isNotBlank() }

/**
 * Whether the Gradle property [name] is set as a flag: `-Pname` and `-Pname=true` enable it,
 * `-Pname=false` or no property leave it off.
 */
internal fun Project.flagProperty(name: String): Boolean =
    findProperty(name)?.toString()?.ifEmpty { true.toString() }?.toBoolean() ?: false
