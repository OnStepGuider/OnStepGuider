plugins {
    id("org.jetbrains.kotlin.jvm")
    application
}

// JVM runner compiles the same pure Kotlin sources that the Android app uses.
kotlin {
    jvmToolchain(17)
    sourceSets.main {
        kotlin.srcDir("../app/src/main/java")
        kotlin.include(
            "com/beichen/guider/sim/**",
            "com/beichen/guider/polar/StarCatalog.kt",
            "com/beichen/guider/polar/PlateSolveMath.kt",
            "com/beichen/guider/polar/NinaAstro.kt",
            "com/beichen/guider/polar/NinaPolarMath.kt",
            "com/beichen/guider/guide/StarDetector.kt",
            "com/beichen/guider/guide/PsfSearch.kt",
            "com/beichen/guider/guide/Phd2AutoFind.kt",
            "com/beichen/guider/guide/StarSaturation.kt",
            "com/beichen/guider/guide/PHD2Algorithms.kt",
            "com/beichen/guider/camera/FrameHub.kt",
            "com/beichen/guider/camera/GuideFrameRecorder.kt",
            "com/beichen/guider/camera/FrameGate.kt",
            "com/beichen/guider/camera/UvcDenoise.kt",
        )
    }
}
sourceSets.main {
    resources {
        srcDir("../app/src/main/assets")
        include("catalog/stars_compact.csv", "stellarium/skydata/stars/**", "stellarium/skydata/dso/**",
            "stellarium/THIRD_PARTY_STELLARIUM_WEB_ENGINE.txt", "stellarium/LICENSE-AGPL-3.0.txt",
            "licenses/THIRD_PARTY_PHD2_AUTOFIND.txt")
    }
}
application {
    mainClass.set("com.beichen.guider.sim.SimulatorMainKt")
    applicationDistribution.from("README.md")
    applicationDistribution.from("examples") { into("examples") }
}
tasks.test {
    systemProperty("java.awt.headless", "true")
}
dependencies {
    testImplementation("junit:junit:4.13.2")
}
