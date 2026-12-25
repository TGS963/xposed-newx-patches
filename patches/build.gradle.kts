group = "app.xposed"

// GitHub Actions sets this to the repository that builds the release.
val repository = providers.environmentVariable("GITHUB_REPOSITORY").getOrElse("xyz-user/xyz-patches")

patches {
    about {
        name = "X-Posed Patches for NewX (fork)"
        description = "X-Posed account location badges for the Compose-based X (NewX)"
        source = "https://github.com/$repository"
        author = "Fork of Sylonin's xposed-newx-patches. Based on AetherMagee's xposed-patches and X-Posed by Alexander Hagenah"
        contact = "na"
        website = "https://github.com/$repository"
        license = "GPLv3"
    }
}

// Separate configuration so gson is available at runtime for the
// generatePatchesList task but never bundled into the APK.
val patchListGeneratorClasspath = configurations.create("patchListGeneratorClasspath")

dependencies {
    compileOnly(libs.gson)
    patchListGeneratorClasspath(libs.gson)
}

tasks {
    register<JavaExec>("generatePatchesList") {
        description = "Build patch with patch list"

        dependsOn(build)

        classpath = sourceSets["main"].runtimeClasspath + patchListGeneratorClasspath
        mainClass.set("util.PatchListGeneratorKt")
    }

    // The bundle's version, shown on post cards.
    processResources {
        val bundleVersion = project.version.toString()
        inputs.property("bundleVersion", bundleVersion)
        filesMatching("app/xposed/patches/version.txt") { expand("version" to bundleVersion) }
    }

    // Used by gradle-semantic-release-plugin.
    publish {
        dependsOn("generatePatchesList")
    }
}
