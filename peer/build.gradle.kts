plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    // 身份密钥与签名：Ed25519（Tink），信封/握手加密后续再加 X25519
    implementation(libs.tink)
    testImplementation(libs.junit)
}
