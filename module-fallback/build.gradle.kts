// Module "fallback": built into the one oNetwork jar; depends only on the module API.

dependencies {
    compileOnly(project(":api"))
    compileOnly(libs.velocity.api)

    testImplementation(project(":api"))
    testImplementation(testFixtures(project(":core")))
    testImplementation(libs.velocity.api)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
    testImplementation(libs.mockito)
}
