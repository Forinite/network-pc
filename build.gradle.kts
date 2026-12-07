import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    kotlin("jvm") version "2.0.21"
    id("org.jetbrains.compose") version "1.7.1"
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21"
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation("org.jetbrains.compose.material:material-icons-extended:1.7.3")
    implementation("org.json:json:20240303")
    implementation("com.google.zxing:core:3.5.3")
    implementation("io.ultreia:bluecove:2.1.1")                      // Bluetooth link to phones that are not on the same Wi-Fi
    implementation("com.googlecode.soundlibs:mp3spi:1.9.5.4")      // MP3 decoding for audio rooms
    implementation("com.googlecode.soundlibs:vorbisspi:1.0.3.3")    // OGG decoding
}

compose.desktop {
    application {
        mainClass = "com.network.app.MainKt"
        nativeDistributions {
            targetFormats(TargetFormat.Msi, TargetFormat.Deb, TargetFormat.Dmg)
            packageName = "Network"
            packageVersion = "1.0." + (System.getenv("GITHUB_RUN_NUMBER") ?: "1")
            description = "Offline social network and file sharing"
            modules("java.instrument", "java.management", "java.naming", "java.sql", "jdk.unsupported")
            windows { menuGroup = "Network"; shortcut = true; upgradeUuid = "b1c8f9a2-6d3e-4f57-9a10-5e2b7c4d8e11"; iconFile.set(project.file("icon.ico")) }
            linux { iconFile.set(project.file("icon.png")) }
        }
    }
}
