plugins {
    alias(libs.plugins.android.application) apply false
    // Not applied: the app has no Compose. Listing it puts Kotlin 2.4.21 on the build
    // classpath, which raises AGP's built-in Kotlin from 2.2.10 to 2.4.21, the same way
    // Nagisumi's build does. Remove only together with Nagisumi.
    alias(libs.plugins.kotlin.compose) apply false
}
