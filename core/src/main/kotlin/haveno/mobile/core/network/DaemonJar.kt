package haveno.mobile.core.network

import haveno.mobile.core.text.tr
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.IOException

/** What a daemon says about the network it is made for. */
data class DaemonJar(val version: String, val dataName: String, val test: Boolean, val traditional: Fees, val crypto: Fees) {
    companion object {
        /** Reads it out of the program without running it. [file] gives a file inside the jar, or null if there is none. */
        fun read(file: (String) -> ByteArray?): DaemonJar {
            fun constants(name: String) = classConstants(file("$name.class") ?: throw BadLink(tr("This file is not a Haveno daemon.")))
            val utils = constants("haveno/core/trade/HavenoUtils")
            // the last one is a sum in there, and 0.001 + 0.008 is 0.009000000000000001 for a computer
            fun share(name: String) = Math.round(utils[name] as Double * 1_000_000) / 1_000_000.0
            fun fees(kind: String) = Fees(share("MAKER_FEE_PCT_$kind"), share("TAKER_FEE_PCT_$kind"), share("MAKER_FEE_FOR_TAKER_WITHOUT_DEPOSIT_PCT_$kind"))
            try {
                val name = constants("haveno/core/app/HavenoExecutable")["DEFAULT_APP_NAME"] as String
                require(Network.DATA_NAME.matches(name))
                return DaemonJar(constants("haveno/common/app/Version")["VERSION"] as String, name, !hasSeedNodes(file("xmr_mainnet.seednodes")), fees("TRADITIONAL"), fees("CRYPTO"))
            } catch (_: RuntimeException) {
                throw BadLink(tr("This Haveno daemon is built differently, so the app cannot read its settings."))
            }
        }

        /** Nobody can join a network without seed nodes. Haveno itself has none for real Monero, only a placeholder. */
        private fun hasSeedNodes(list: ByteArray?) = list?.decodeToString().orEmpty().lines().any { Regex("[a-z2-7]{56}\\.onion:\\d+.*").matches(it.trim()) }

        /** The constant fields of a compiled Java class by name (Java Virtual Machine Specification, chapter 4). */
        internal fun classConstants(bytes: ByteArray): Map<String, Any> = DataInputStream(ByteArrayInputStream(bytes)).run {
            if (readInt() != 0xCAFEBABE.toInt()) throw IOException("Not a Java class")
            skipBytes(4)
            val pool = arrayOfNulls<Any>(readUnsignedShort())
            /** Points to the text of a string constant, which may come later. */
            class Text(val at: Int)
            var i = 1
            while (i < pool.size) {
                when (val tag = readUnsignedByte()) {
                    1 -> pool[i] = readUTF()
                    3 -> pool[i] = readInt()
                    4 -> pool[i] = readFloat()
                    5 -> pool[i++] = readLong() // takes two places
                    6 -> pool[i++] = readDouble()
                    8 -> pool[i] = Text(readUnsignedShort())
                    7, 16, 19, 20 -> skipBytes(2)
                    15 -> skipBytes(3)
                    9, 10, 11, 12, 17, 18 -> skipBytes(4)
                    else -> throw IOException("Unknown entry $tag in a Java class")
                }
                i++
            }
            skipBytes(6)
            skipBytes(2 * readUnsignedShort())
            buildMap {
                repeat(readUnsignedShort()) {
                    skipBytes(2)
                    val name = pool[readUnsignedShort()] as String
                    skipBytes(2)
                    repeat(readUnsignedShort()) {
                        val attribute = pool[readUnsignedShort()]
                        val length = readInt()
                        if (attribute == "ConstantValue") pool[readUnsignedShort()].let { put(name, (if (it is Text) pool[it.at] else it)!!) }
                        else skipBytes(length)
                    }
                }
            }
        }
    }
}
