// For Actions only: Maven Central turns away busy shared runners (HTTP 429), so use the mirror Google hosts.
val m = "https://maven-central.storage-download.googleapis.com/maven2/"
fun RepositoryHandler.swap() = withType<MavenArtifactRepository>().configureEach {
    if (url.toString().contains("repo.maven.apache.org")) setUrl(m)
}
beforeSettings { pluginManagement.repositories.swap() }
settingsEvaluated { pluginManagement.repositories.swap(); dependencyResolutionManagement.repositories.swap() }
allprojects { tasks.withType<Test>().configureEach { systemProperty("robolectric.dependency.repo.url", m) } }
