plugins { id("org.jetbrains.kotlin.jvm"); application }
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
dependencies { implementation(project(":core")) }
application { mainClass.set("nets.desktop.MainKt") }
tasks.named<JavaExec>("run") { workingDir = rootDir }
/** Checks the maths against the Python answers: gradlew :desktop:selfTest */
tasks.register<JavaExec>("selfTest") {
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("nets.desktop.SelfTestKt")
    workingDir = rootDir
    args("testdata")
}
