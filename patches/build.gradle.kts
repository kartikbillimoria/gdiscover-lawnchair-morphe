import org.gradle.jvm.tasks.Jar

group = "app.morphe.discover"
version = (findProperty("releaseVersion") as String?)?.removePrefix("v")?.ifBlank { null }
    ?: (findProperty("version") as String?)?.ifBlank { null }
    ?: "1.1.0"

patches {
    about {
        name = "Google Discover MicroG Patches"
        description =
            "Side-by-side MicroG / Morphe MicroG / ReVanced GmsCore Discover provider for third-party launchers on Google App 17.32+ / 17.83+"
        source = "https://github.com/kartikbillimoria/gdiscover-morphe"
        author = "itseyesack"
        contact = "https://github.com/kartikbillimoria/gdiscover-morphe/issues"
        website = "https://github.com/kartikbillimoria/gdiscover-morphe"
        license = "GNU General Public License v3.0"
    }
}

tasks.named<Jar>("jar") {
    archiveBaseName.set("gdiscover-morphe")
}
