package com.wangzan101.mika.peer.identity

/**
 * 握手里证明「我持有这个身份」的一方：本机是 [Identity]，测试里可以换成固定种子的实现，让整段握手可复现。
 */
interface Signer {
    /** 原始 32 字节 Ed25519 公钥。 */
    val publicKey: ByteArray

    /** 64 字节原始 Ed25519 签名。 */
    fun sign(message: ByteArray): ByteArray
}
