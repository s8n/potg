import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions.jvmTarget.set(JvmTarget.JVM_17)
}

dependencies {
    testImplementation(libs.junit)
}

tasks.test {
    // ExternalTest runs only if this points at the native drivers built for this computer.
    inputs.property("drivers", providers.environmentVariable("POTG_DRIVERS").orElse(""))
}
