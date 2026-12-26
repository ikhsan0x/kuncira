import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Everything that does not need Android: keys, addresses, transactions and network access. It is tested on a plain JVM.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin {
    explicitApi = null
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
        allWarningsAsErrors = true
    }
}

val shared = rootProject.layout.projectDirectory.dir("../shared")
tasks.processResources {
    from(shared) { include("networks.json", "dapps.json", "test-vectors/accounts.json", "test-vectors/bip39.json", "test-vectors/passkey.json") }
}
tasks.test {
    inputs.dir(shared)
    systemProperty("kuncira.shared", shared.asFile.path)
    systemProperty("kuncira.live", providers.environmentVariable("KUNCIRA_LIVE").getOrElse(""))
    systemProperty("kuncira.anvil", providers.environmentVariable("KUNCIRA_ANVIL").getOrElse(""))
    for (name in listOf("NODE", "KEY", "TOKEN")) systemProperty("kuncira.tron.${name.lowercase()}", providers.environmentVariable("KUNCIRA_TRON_$name").getOrElse(""))
    // Used by the Bitcoin test node, which starts with the environment of these tests.
    inputs.property("kuncira.bitcoin.core", providers.environmentVariable("KUNCIRA_BITCOIN_CORE").getOrElse(""))
    jvmArgs("--enable-native-access=ALL-UNNAMED")
}

dependencies {
    api(libs.coroutines.core)
    api(libs.serialization.json)
    implementation(libs.bitcoin.kmp)
    implementation(libs.bouncycastle)
    implementation(libs.okhttp)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.junit)
    testImplementation(libs.mockwebserver)
    testRuntimeOnly(libs.secp256k1.jni.jvm)
}
