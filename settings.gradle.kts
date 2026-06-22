plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}
rootProject.name = "termora"

listOf(
    "editor",
    "smb",
    "sync",
    "webdav",
).forEach { include("plugins:$it") }
