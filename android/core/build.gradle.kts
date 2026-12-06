// Pure Kotlin/JVM protocol library (no Android dependencies), so it runs in
// plain JVM unit tests and is used unchanged by the Android app.
apply(plugin = "org.jetbrains.kotlin.jvm")

configure<JavaPluginExtension> {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    kotlinOptions.jvmTarget = "17"
}

dependencies {
    "implementation"("org.jetbrains.kotlin:kotlin-stdlib:1.9.22")
    "testImplementation"("junit:junit:4.13.2")
    "testImplementation"("com.google.code.gson:gson:2.10.1")
}

tasks.withType<Test>().configureEach {
    systemProperty("contri.vectors", rootProject.file("../test-vectors/v1.json").absolutePath)
    testLogging {
        events("passed", "failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
