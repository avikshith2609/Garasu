plugins {
    alias(mihonx.plugins.android.application)
}
android {
    namespace = "ext.fake"
    defaultConfig {
        applicationId = "eu.kanade.tachiyomi.extension.en.fake"
        versionCode = 1
        versionName = "1.4.1"
    }
}
configurations.configureEach {
    if (name.endsWith("RuntimeClasspath")) {
        exclude(group = "org.jetbrains.kotlin")
        exclude(group = "org.jetbrains.kotlinx")
        exclude(group = "org.jetbrains")
    }
}
dependencies {
    compileOnly(projects.sourceApi)
    compileOnly(libs.bundles.okhttp)
    compileOnly(libs.rxJava)
}
