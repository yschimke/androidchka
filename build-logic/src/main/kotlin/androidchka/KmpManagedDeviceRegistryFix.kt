package androidchka

import org.gradle.api.Project

/**
 * Works around an AGP bug in `com.android.kotlin.multiplatform.library`: custom Gradle Managed
 * Device types registered through `androidComponents.managedDeviceRegistry` are never seen when
 * device-test tasks are created, so configuration fails with "Unsupported managed device type".
 *
 * The KMP plugin keeps two registries. `KotlinMultiplatformAndroidPlugin.managedDeviceRegistry`
 * is the one `androidComponents` exposes (where plugins such as compose-preview register their
 * device), while `KmpGlobalTaskCreationConfigImpl` builds its own empty one, which
 * `TaskManager.createTestDevicesForVariant` queries. Checked in AGP 9.3.0-alpha01, 9.5.2 and
 * 9.6.0-alpha01.
 *
 * This points the task-creation config's registry at the plugin's, so both see the same
 * registrations. It uses AGP internals via reflection and returns false (leaving the build as it
 * was) when they don't match, so callers can fall back to not registering custom devices.
 */
object KmpManagedDeviceRegistryFix {
    private const val INTERNAL_PLUGIN =
        "com.android.build.gradle.internal.plugins.KotlinMultiplatformAndroidPlugin"

    /** Must run after the KMP plugin is applied and before its `afterEvaluate` creates tasks. */
    fun apply(project: Project): Boolean =
        try {
            // `com.android.kotlin.multiplatform.library` is a thin public wrapper that applies the
            // internal plugin, which owns the registries.
            val plugin = project.plugins.firstOrNull { p ->
                generateSequence<Class<*>>(p.javaClass) { it.superclass }.any { it.name == INTERNAL_PLUGIN }
            } ?: error("$INTERNAL_PLUGIN is not applied")
            val pluginRegistry = plugin.javaClass.getMethod("getManagedDeviceRegistry").invoke(plugin)
            val global = findField(plugin.javaClass, "global").get(plugin)
                ?: error("KotlinMultiplatformAndroidPlugin.global is not set yet")
            val registryField = findField(global.javaClass, "managedDeviceRegistry")
            check(registryField.type.isInstance(pluginRegistry)) {
                "registry types differ: ${registryField.type.name} vs ${pluginRegistry.javaClass.name}"
            }
            if (registryField.get(global) !== pluginRegistry) registryField.set(global, pluginRegistry)
            true
        } catch (e: Exception) {
            project.logger.warn(
                "[androidchka] ${project.path}: couldn't share the KMP managed device registry " +
                    "(${e.javaClass.simpleName}: ${e.message}); custom managed devices are disabled here."
            )
            false
        }

    private fun findField(start: Class<*>, name: String): java.lang.reflect.Field {
        var c: Class<*>? = start
        while (c != null) {
            c.declaredFields.firstOrNull { it.name == name }?.let {
                it.isAccessible = true
                return it
            }
            c = c.superclass
        }
        throw NoSuchFieldException("${start.name}.$name")
    }
}
