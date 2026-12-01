// AGP 9 compiles Kotlin itself ("built-in Kotlin"). Declaring the Kotlin plugin here
// without applying it only pins the Kotlin compiler version AGP uses.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.android) apply false
}
