// oNetwork: o-net's Velocity plugin. One jar (built by :plugin) made of the api, the core and one project per module.

// CI builds carry the commit, e.g. 1.0.0+b23e7e6, so /network version shows which build runs.
val buildVersion: String = providers.environmentVariable("GITHUB_SHA").orNull
    ?.let { sha -> "${project.version}+${sha.take(7)}" }
    ?: project.version.toString()

subprojects {
    apply(plugin = "java-library")

    group = rootProject.group
    version = buildVersion

    extensions.configure<JavaPluginExtension> {
        toolchain.languageVersion = JavaLanguageVersion.of(25)
    }

    tasks.withType<JavaCompile>().configureEach {
        options.encoding = "UTF-8"
        options.release = 25
        options.compilerArgs.addAll(listOf("-Xlint:all", "-Xlint:-processing", "-Xlint:-serial"))
    }

    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
        // Mockito's inline mock maker attaches an agent at runtime.
        jvmArgs("-XX:+EnableDynamicAgentLoading", "-Xshare:off")
        testLogging {
            events("passed", "skipped", "failed")
            exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
            showStandardStreams = false
        }
    }
}
