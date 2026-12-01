plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    // 身份密钥与签名：Ed25519（Tink），信封/握手加密后续再加 X25519
    implementation(libs.tink)
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.junit)
}
