pluginManagement {
    repositories {
        google()
        // Google-spiegel van Maven Central (snel en betrouwbaar), daarna het origineel
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        // Google-spiegel van Maven Central (snel en betrouwbaar), daarna het origineel
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
    }
}
rootProject.name = "Sloppie"
include(":app")
