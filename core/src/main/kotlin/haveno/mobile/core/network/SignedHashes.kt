package haveno.mobile.core.network

import haveno.mobile.core.text.tr
import java.io.IOException
import org.bouncycastle.bcpg.HashAlgorithmTags
import org.bouncycastle.openpgp.PGPPublicKeyRingCollection
import org.bouncycastle.openpgp.PGPSignature
import org.bouncycastle.openpgp.PGPSignatureList
import org.bouncycastle.openpgp.PGPUtil
import org.bouncycastle.openpgp.bc.BcPGPObjectFactory
import org.bouncycastle.openpgp.operator.bc.BcKeyFingerprintCalculator
import org.bouncycastle.openpgp.operator.bc.BcPGPContentVerifierBuilderProvider

/** The list of checksums that comes with a release, once its signature was found to be good. */
class SignedHashes private constructor(
    /** When it was signed, in seconds. Part of what is signed, so an old list cannot pretend to be new. */
    val signed: Long, private val hashes: Map<String, String>,
) {
    fun of(file: String): String = hashes[file] ?: throw BadLink(tr("The signed list of this release does not have {0}, or has it twice.", file))

    companion object {
        private val STRONG = setOf(HashAlgorithmTags.SHA256, HashAlgorithmTags.SHA384, HashAlgorithmTags.SHA512)

        /** Throws unless [signature] was made over exactly [list] with [key]. */
        fun verify(list: ByteArray, signature: ByteArray, key: String): SignedHashes {
            val good = try {
                val made = (BcPGPObjectFactory(PGPUtil.getDecoderStream(signature.inputStream())).nextObject() as PGPSignatureList).single()
                val signer = keys(key).getPublicKey(made.keyID) ?: throw BadLink(tr("This release was signed with another key than the one of this network."))
                // The dates of the key are not looked at: the network may extend them, and only their website would know. The key itself stays the same.
                made.init(BcPGPContentVerifierBuilderProvider(), signer)
                made.update(list)
                made.takeIf { it.signatureType == PGPSignature.BINARY_DOCUMENT && it.hashAlgorithm in STRONG && it.verify() }
            } catch (e: BadLink) {
                throw e
            } catch (_: Exception) { null } ?: throw BadLink(tr("The signature of this release is wrong. It may have been manipulated."))
            return SignedHashes(good.creationTime.time / 1000, parse(list.decodeToString()))
        }

        /** The name of a file, and below it "sha256:" with its checksum. A file named twice is left out, because nobody knows which one is meant. */
        private fun parse(text: String): Map<String, String> {
            val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
            return lines.zipWithNext().mapNotNull { (name, hash) -> Regex("sha256:([0-9a-fA-F]{64})").matchEntire(hash)?.let { name to it.groupValues[1].lowercase() } }
                .groupBy({ it.first }, { it.second }).filterValues { it.size == 1 }.mapValues { it.value.single() }
        }

        private fun keys(armored: String) = PGPPublicKeyRingCollection(PGPUtil.getDecoderStream(armored.toByteArray().inputStream()), BcKeyFingerprintCalculator())

        /** For the user to compare with what the network says. Null if [armored] is not exactly one public key. */
        fun fingerprint(armored: String): String? = try {
            keys(armored).keyRings.asSequence().single().publicKey.fingerprint.joinToString("") { "%02X".format(it) }.chunked(4).joinToString(" ")
        } catch (_: Exception) { null }
    }
}
