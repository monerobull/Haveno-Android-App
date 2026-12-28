// Everything that decides what the user sees about their money, free of Android so it is testable on the JVM.
plugins {
    `java-library`
    alias(libs.plugins.kotlin.jvm)
}

kotlin { jvmToolchain(21) }
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    api(project(":proto"))
    api(libs.okhttp)
    implementation(libs.grpc.okhttp)
    implementation(libs.commons.compress)
    implementation(libs.bouncycastle.pgp)
    // Android brings it along
    compileOnly(libs.json)
    testImplementation(libs.json)
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.grpc.inprocess)
    testImplementation(libs.okhttp.mockwebserver)
}

tasks.test {
    // WordsTest looks through the texts of the app, WebsiteTest compares the pages of the website
    inputs.dir("../app/src/main/kotlin")
    inputs.dir("../website")
    testLogging { events("failed", "skipped"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
