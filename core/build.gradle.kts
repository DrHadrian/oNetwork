// The core: module registry and lifecycle, /network, config and lang files, health checks, server status.

plugins {
    `java-test-fixtures`
}

dependencies {
    api(project(":api"))
    compileOnly(libs.velocity.api)
    // Comment-preserving YAML for config and lang files; shaded and relocated by :plugin.
    implementation(libs.snakeyaml)

    testImplementation(libs.velocity.api)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
    testImplementation(libs.mockito)

    // Shared by the tests of every project: a fake proxy bridge and a ready-made test core.
    testFixturesImplementation(libs.velocity.api)
    testFixturesImplementation(platform(libs.junit.bom))
    testFixturesImplementation(libs.junit.jupiter)
    testFixturesImplementation(libs.mockito)
}

// Sources of the exact APIs we compile against (Velocity, Adventure, Brigadier), for reading them
// offline from the ci-results branch. Run by CI with --no-configuration-cache.
tasks.register("apiSources") {
    notCompatibleWithConfigurationCache("resolves sources jars of the compile classpath at execution time")
    val target = layout.buildDirectory.dir("api-sources")
    doLast {
        val out = target.get().asFile
        out.mkdirs()
        val ids = configurations.getByName("compileClasspath").incoming.resolutionResult.allComponents
            .mapNotNull { it.id as? org.gradle.api.artifacts.component.ModuleComponentIdentifier }
            .filter { it.group.startsWith("com.velocitypowered") || it.group.startsWith("net.kyori") || it.group == "org.yaml" }
        for (id in ids) {
            val dependency = project.dependencies.create("${id.group}:${id.module}:${id.version}:sources")
            val detached = configurations.detachedConfiguration(dependency).apply { isTransitive = false }
            try {
                detached.resolve().forEach { it.copyTo(out.resolve(it.name), overwrite = true) }
            } catch (e: Exception) {
                logger.warn("no sources for ${id.displayName}: ${e.message}")
            }
        }
    }
}
