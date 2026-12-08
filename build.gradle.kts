buildscript {
    dependencies {
        // AGP 9 has built-in Kotlin (bundles KGP 2.2.10); pin a newer KGP explicitly.
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.21")
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}
