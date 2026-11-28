import java.io.File
import java.util.Properties
import javax.inject.Inject
import org.gradle.api.DefaultTask
import org.gradle.api.file.Directory
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations

plugins {
    id("com.android.application")
}

/** Repository root: the Cargo workspace and the fetched Zig inputs are here. */
val repoRoot: Directory = rootProject.layout.projectDirectory.dir("..")

/** Both Zig builds use the local toolchain override before the environment and PATH. */
val zigExecutable = providers.fileContents(rootProject.layout.projectDirectory.file("local.properties"))
    .asText.orElse("")
    .map { text ->
        Properties().apply { load(text.reader()) }
            .getProperty("zig.path")?.trim()?.takeIf { it.isNotEmpty() }
    }
    .orElse(providers.environmentVariable("ZIG"))
    .orElse("zig")

android {
    namespace = "io.github.mthli.appine.ssh"

    compileSdk = 37
    ndkVersion = "29.0.14206865"

    defaultConfig {
        applicationId = "io.github.mthli.appine.ssh"
        minSdk = 30
        targetSdk = 37
        versionCode = 1
        versionName = "0.1"
    }

    buildTypes {
        release {
            // A demo: no shrinking or signing beyond the local debug key
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        jniLibs.useLegacyPackaging = false
    }

    lint {
        // sshj references optional GSS classes Android does not ship; the demo uses password/key
        // auth only. Everything else stays an error. BouncyCastle is not a lint issue id.
        warningsAsErrors = true
        disable += "InvalidPackage"
        disable += "MissingClass"
        disable += "UnusedResources"
        informational += listOf(
            "GradleDependency",
            "AndroidGradlePluginVersion",
            "OldTargetApi",
            "ExpiringTargetSdkVersion",
            "OutdatedLibrary",
        )
    }
}

kotlin {
    compilerOptions {
        allWarningsAsErrors = true
    }
}

dependencies {
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.core)
    implementation(libs.material)
    implementation(libs.sshj)
    implementation(libs.bouncycastle.prov)
    implementation(libs.bouncycastle.pkix)
    implementation(libs.slf4j.nop)
}

/**
 * The default lint task writes this report; print it even when lint fails the build. The path is
 * resolved at configuration time, and no `textOutput` override is used.
 */
val sshLintText = layout.buildDirectory.file(
    "intermediates/lint_intermediate_text_report/debug/lintReportDebug/lint-results-debug.txt",
).get().asFile
val printSshLintReport = tasks.register("printSshLintReport") {
    outputs.upToDateWhen { false }
    doLast {
        if (sshLintText.isFile) println(sshLintText.readText())
    }
}
tasks.configureEach {
    if (name == "lintDebug") finalizedBy(printSshLintReport)
}

androidComponents {
    onVariants { variant ->
        val suffix = variant.name.replaceFirstChar(Char::uppercase)
        val buildRust = tasks.register<CargoNdkTask>("buildRust$suffix") {
            workspace.set(repoRoot)
            zig.set(zigExecutable)
            ndkDirectory.set(androidComponents.sdkComponents.ndkDirectory.map { it.asFile.path })
            outputDir.set(layout.buildDirectory.dir("generated/rust/${variant.name}/jniLibs"))
        }
        variant.sources.jniLibs?.addGeneratedSourceDirectory(buildRust, CargoNdkTask::outputDir)
    }
}

/**
 * Builds the same native library as the app, which also carries the standalone terminal used
 * here: nothing starts a kernel, so its JNI entry points stay unused.
 */
abstract class CargoNdkTask : DefaultTask() {
    @get:Internal
    abstract val workspace: DirectoryProperty

    @get:Input
    abstract val zig: Property<String>

    @get:Input
    abstract val ndkDirectory: Property<String>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @get:Inject
    abstract val exec: ExecOperations

    init {
        // cargo does its own incremental builds
        outputs.upToDateWhen { false }
    }

    @TaskAction
    fun build() {
        val root = workspace.get().asFile
        exec.exec {
            workingDir = root
            executable = cargo()
            args(
                "ndk", "-t", "arm64-v8a", "--platform", "30",
                "-o", outputDir.get().asFile.path,
                "build", "-p", "appine-android", "--profile", "release",
            )
            environment("ANDROID_NDK_HOME", ndkDirectory.get())
            environment("ANDROID_NDK_ROOT", ndkDirectory.get())
            environment("ZIG", zig.get())
            environment("CARGO_TARGET_DIR", File(root, "target/android-ssh").path)
        }
    }

    private fun cargo(): String = File(System.getProperty("user.home"), ".cargo/bin/cargo")
        .takeIf { it.canExecute() }?.path ?: "cargo"
}