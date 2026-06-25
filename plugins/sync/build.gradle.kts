plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlinx.serialization)
}


project.version = "0.0.4"


dependencies {
    testImplementation(kotlin("test"))
    testImplementation(project(":"))
    testRuntimeOnly(project(":"))
    compileOnly(project(":"))
}

apply(from = "$rootDir/plugins/common.gradle.kts")
