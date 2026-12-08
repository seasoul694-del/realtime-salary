// 根构建脚本，只声明插件版本，不应用到根工程。
// AGP 9 起内置 Kotlin 支持，不再应用 org.jetbrains.kotlin.android；
// 顶层声明 org.jetbrains.kotlin.plugin.compose 2.5.0 会把内置 KGP 对齐到 2.5.0。
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
}
