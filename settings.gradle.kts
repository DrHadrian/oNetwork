rootProject.name = "oNetwork"

include("api", "core", "module-join", "module-fallback", "plugin")

dependencyResolutionManagement {
    repositories {
        mavenCentral()
        maven("https://repo.papermc.io/repository/maven-public/") {
            name = "papermc"
        }
    }
}
