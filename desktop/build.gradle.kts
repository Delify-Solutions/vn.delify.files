import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    kotlin("jvm")
    id("org.jetbrains.compose")
    id("org.jetbrains.kotlin.plugin.compose")
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    implementation(project(":core"))
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.8.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.json:json:20240303")

    testImplementation("junit:junit:4.13.2")
}

compose.desktop {
    application {
        mainClass = "vn.delify.files.desktop.MainKt"

        nativeDistributions {
            // Compose rejects formats belonging to another OS, so each build machine
            // declares its own via -PdesktopTargets (see the CI matrix and README).
            val requested = (findProperty("desktopTargets") as String?)
                ?.split(',')
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                ?.map { TargetFormat.valueOf(it) }
                ?: listOf(TargetFormat.Dmg, TargetFormat.Msi)
            targetFormats(*requested.toTypedArray())
            packageName = "DeFiles"
            packageVersion = "1.0.3"
            description = "DeFiles - trình quản lý tệp cho S3 và WebDAV"
            vendor = "Delify Solutions"
            copyright = "© Delify Solutions (delify.vn)"

            // Keep the JVM image usable for OkHttp, TLS and zip/image handling.
            modules(
                "java.desktop",
                "java.naming",
                "java.management",
                "java.prefs",
                "jdk.unsupported",
                "jdk.httpserver",
            )

            macOS {
                bundleID = "vn.delify.files.desktop"
                dockName = "DeFiles"
            }

            linux {
                packageName = "defiles"
                menuGroup = "DeFiles"
                appCategory = "Utility"
                debMaintainer = "contact@delify.vn"
            }

            windows {
                menuGroup = "DeFiles"
                upgradeUuid = "4b7f9a52-6d1c-4a8e-9d3c-2f6bb0a1c9e7"
                // Stable per-machine install directory. packageMsi must be run on Windows.
                menu = true
                shortcut = true
            }
        }
    }
}

/*
 * The workstation only provides Homebrew's JDK. Compose's packaging task refuses to run with
 * Homebrew builds by default even though jpackage works. Configure by name/reflection because
 * the plugin task type lives in the buildscript classloader; no root Gradle file is touched.
 */
gradle.taskGraph.whenReady {
    val checkTask = allTasks.firstOrNull { it.name == "checkRuntime" } ?: return@whenReady
    val getter = checkTask.javaClass.methods.firstOrNull { it.name == "getCheckJdkVendor" }
        ?: return@whenReady
    @Suppress("UNCHECKED_CAST")
    val property = getter.invoke(checkTask) as? org.gradle.api.provider.Property<Boolean>
        ?: return@whenReady
    property.set(false)
}
