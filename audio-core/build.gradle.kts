plugins {
    id("org.jetbrains.kotlin.jvm")
    jacoco
    id("info.solidsoft.pitest")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    // Integration test: run real Vosk (desktop build) on audio produced by this module.
    testImplementation("com.alphacephei:vosk:0.3.45")
    testImplementation("org.json:json:20240303")
}

tasks.test {
    useJUnitPlatform()
    // The integration test loads the app's bundled model; large models need a big heap.
    maxHeapSize = "3g"
    systemProperty("vosk.model", rootProject.file("app/src/main/assets/model-en-us").absolutePath)
    finalizedBy(tasks.jacocoTestReport)
}

tasks.jacocoTestReport { reports { xml.required.set(true); html.required.set(true) } }
tasks.jacocoTestCoverageVerification {
    violationRules { rule { limit { counter = "LINE"; minimum = "0.90".toBigDecimal() } } }
}
tasks.check { dependsOn(tasks.jacocoTestCoverageVerification) }

pitest {
    junit5PluginVersion.set("1.2.1")
    pitestVersion.set("1.15.0")
    targetClasses.set(listOf("com.laud.localtranscript.audio.*", "com.laud.localtranscript.dictation.*"))
    // The Vosk integration test is slow and not a unit test; mutate against the unit tests only.
    excludedTestClasses.set(listOf("*IntegrationTest"))
    mutationThreshold.set(90)
    outputFormats.set(listOf("HTML", "XML"))
    timestampedReports.set(false)
}
