// The module API: what a module sees (Module, ModuleContext, health checks, config, text helpers)
// and the typed services modules offer each other (FallbackService). Modules depend only on this.

dependencies {
    compileOnly(libs.velocity.api)

    testImplementation(libs.velocity.api)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
}
