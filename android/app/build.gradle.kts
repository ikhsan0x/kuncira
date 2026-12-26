import com.sun.management.OperatingSystemMXBean
import java.lang.management.ManagementFactory
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

fun environment(name: String): String? = providers.environmentVariable(name).orNull
val memory = ManagementFactory.getPlatformMXBean(OperatingSystemMXBean::class.java).totalMemorySize // in bytes

android {
    namespace = "org.kuncira.wallet"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    buildToolsVersion = "37.0.0"

    defaultConfig {
        // Phones know the app by this name, so it can never change after the first release. The packages of the code are something else.
        applicationId = "space.kevincode.kuncira"
        minSdk = 30 // the first version that can ask for a fingerprint or PIN on every use of a key
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
        // A build is named after its commit, never after the time, so that it can be reproduced.
        buildConfigField("String", "COMMIT", "\"${environment("KUNCIRA_COMMIT") ?: "development"}\"")
        // Passkeys belong to this address for good. The web app uses it too, and names this app in /.well-known/assetlinks.json.
        buildConfigField("String", "PASSKEY_SITE", "\"app.kuncira.kevincode.space\"")
    }
    signingConfigs {
        // The release key stays outside the repository. Without it the release APK is left unsigned.
        environment("KUNCIRA_KEYSTORE")?.let { path ->
            create("release") {
                storeFile = file(path)
                storePassword = environment("KUNCIRA_KEYSTORE_PASSWORD")
                keyAlias = environment("KUNCIRA_KEY_ALIAS")
                keyPassword = environment("KUNCIRA_KEY_PASSWORD") ?: environment("KUNCIRA_KEYSTORE_PASSWORD")
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
            vcsInfo.include = false
        }
        // The release build under another name and with a throwaway key, for trying it on a phone.
        create("preview") {
            initWith(getByName("release"))
            applicationIdSuffix = ".preview"
            versionNameSuffix = "-preview"
            buildConfigField("String", "PASSKEY_SITE", "\"preview.kuncira.kevincode.space\"")
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    androidResources {
        localeFilters += setOf("en", "in")
        ignoreAssetsPatterns += "PublicSuffixDatabase.list" // OkHttp reads it only for cookies, which this app does not use
        generateLocaleConfig = true // lets people choose the language of this app in the phone settings
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    // Nearly every phone needs only the first APK. The universal one runs everywhere, emulators included.
    // All have the same version code, so people can change from one to another.
    splits.abi {
        isEnable = true
        reset()
        include("arm64-v8a", "armeabi-v7a")
        isUniversalApk = true
    }
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
    packaging {
        dex.useLegacyPackaging = true // compressed, which makes the download much smaller
        jniLibs.excludes += "lib/x86/**" // no phone with Android 11 has such a processor
        // The license texts are in assets/licenses.txt, once. Kotlin's own metadata is only for reflection.
        resources.excludes += setOf("META-INF/{AL2.0,LGPL2.1}", "META-INF/versions/**", "META-INF/*.version", "META-INF/**/LICENSE.txt", "org/bouncycastle/**", "DebugProbesKt.bin", "kotlin-tooling-metadata.json", "**/*.kotlin_builtins")
    }
    testOptions.unitTests {
        isIncludeAndroidResources = true
        all {
            val shared = rootProject.layout.projectDirectory.dir("../shared")
            it.inputs.dir(shared)
            it.inputs.file(rootProject.layout.projectDirectory.file("../web/static/.well-known/assetlinks.json"))
            it.systemProperty("kuncira.shared", shared.asFile.path)
            it.systemProperty("kuncira.anvil", environment("KUNCIRA_ANVIL").orEmpty())
            it.systemProperty("roborazzi.test.record", "true") // pictures of the screens go to build/shots
            it.systemProperty("kuncira.film", environment("KUNCIRA_FILM").orEmpty()) // "true" saves every frame of the opening in build/film
            it.jvmArgs("--enable-native-access=ALL-UNNAMED")
            it.maxHeapSize = "2g"
            // Every process takes up to 2 GB, besides Gradle and the Kotlin compiler. WSL on a computer with 16 GB offers only half of it.
            it.maxParallelForks = if (memory < 12_000_000_000) 1 else 3
        }
    }
    lint {
        warningsAsErrors = true
        abortOnError = true
        checkDependencies = false
        // Versions are raised on purpose, and the shared sentences include some that only the web app uses.
        // CredentialDependency asks for the closed Google library, see the dependency on credentials.
        disable += setOf("CredentialDependency", "GradleDependency", "AndroidGradlePluginVersion", "NewerVersionAvailable", "UnusedResources", "Typos")
    }
}
kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
        allWarningsAsErrors = true
    }
}

dependencies {
    implementation(project(":core"))
    implementation(platform(libs.compose.bom))
    implementation(libs.activity.compose)
    implementation(libs.camera.camera2)
    implementation(libs.camera.compose)
    implementation(libs.camera.lifecycle)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui)
    implementation(libs.core.ktx)
    implementation(libs.coroutines.android)
    // Without credentials-play-services-auth, which is closed source. So passkeys need Android 14, where they are part of the system.
    // The biometric library is only for apps that keep passkeys themselves. It brings many old libraries and another permission.
    implementation(libs.credentials) { exclude(group = "androidx.biometric") }
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.navigation3.ui)
    implementation(libs.secp256k1.jni.android)
    implementation(libs.webkit)
    implementation(libs.zxing)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.junit)
    testImplementation(libs.okhttp)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testRuntimeOnly(libs.secp256k1.jni.jvm)
    debugImplementation(libs.compose.ui.test.manifest)
}

/** Writes the licenses of everything inside the app. A library from a group that is not listed here stops the build until somebody has read its license. */
abstract class LicenseList : DefaultTask() {
    @get:Input abstract val modules: ListProperty<String>
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE) abstract val texts: DirectoryProperty
    @get:OutputDirectory abstract val output: DirectoryProperty

    @TaskAction fun write() {
        val apache = Regex("""androidx\..+|com\.google\.(auto\.value|code\.findbugs|dagger|errorprone|guava|zxing)|com\.squareup\.(okhttp3|okio)|fr\.acinq\.(bitcoin|secp256k1)|(jakarta|javax)\.inject|org\.jetbrains(\.kotlin|\.kotlinx)?|org\.jspecify""")
        val (others, usual) = modules.get().distinct().sorted().partition { !apache.matches(it.substringBefore(':')) }
        val known = mapOf("org.bouncycastle" to "bouncycastle", "org.checkerframework" to "checker-qual")
        fun text(name: String) = texts.file("$name.txt").get().asFile.readText().trim()
        val parts = buildList {
            add("Kuncira is licensed under the GNU General Public License v3.0.\nSource code: https://github.com/ikhsan0x/kuncira")
            add("It includes the following software.")
            for (id in others) add("$id\n\n" + text(known[id.substringBefore(':')] ?: throw GradleException("Read the license of $id, then add it to app/build.gradle.kts")))
            add("libsecp256k1\n\n" + text("libsecp256k1"))
            add("Plus Jakarta Sans and JetBrains Mono\n\n" + text("fonts"))
            add("Logos of the apps in the browser\n\n" + text("logos"))
            add("Apache License 2.0:\n" + usual.joinToString("\n"))
            add(text("Apache-2.0"))
        }
        output.file("licenses.txt").get().asFile.writeText(parts.joinToString("\n\n\n") + "\n")
    }
}
androidComponents.onVariants { variant ->
    val list = tasks.register<LicenseList>("list${variant.name.replaceFirstChar { it.uppercase() }}Licenses") {
        texts = rootProject.layout.projectDirectory.dir("licenses")
        modules = variant.runtimeConfiguration.incoming.artifacts.resolvedArtifacts.map { all -> all.mapNotNull { (it.id.componentIdentifier as? ModuleComponentIdentifier)?.displayName } }
    }
    variant.sources.assets?.addGeneratedSourceDirectory(list, LicenseList::output)
}
