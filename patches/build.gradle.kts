import org.gradle.jvm.tasks.Jar

group = "app.morphe.discover"
version = (findProperty("releaseVersion") as String?)?.removePrefix("v")?.ifBlank { null }
    ?: (findProperty("version") as String?)?.ifBlank { null }
    ?: "1.1.0"

patches {
    about {
        name = "Google Discover & Lawnchair Patches"
        description =
            "Side-by-side MicroG / Morphe MicroG / ReVanced GmsCore Google Discover (-1) provider (17.32+ / 17.83+) plus Lawnchair launcher fixes and enhancements"
        source = "https://github.com/kartikbillimoria/gdiscover-lawnchair-morphe"
        author = "itseyesack, kartikbillimoria"
        contact = "https://github.com/kartikbillimoria/gdiscover-lawnchair-morphe/issues"
        website = "https://github.com/kartikbillimoria/gdiscover-lawnchair-morphe"
        license = "GNU General Public License v3.0"
    }
}

tasks.named<Jar>("jar") {
    // Keep existing artifact base name so release asset URLs and local scripts remain compatible.
    archiveBaseName.set("gdiscover-morphe")
}
