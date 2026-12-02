package com.nuvio.app.core.network

// Adapted from Nuvio Native Legacy by Mauro Trindade (GPL-3.0), revision 8425838a2.

import java.net.InetAddress
import org.xbill.DNS.AAAARecord
import org.xbill.DNS.ARecord
import org.xbill.DNS.CNAMERecord
import org.xbill.DNS.DClass
import org.xbill.DNS.Flags
import org.xbill.DNS.Message
import org.xbill.DNS.Name
import org.xbill.DNS.Rcode
import org.xbill.DNS.SOARecord
import org.xbill.DNS.Section
import org.xbill.DNS.Type

private val zone = Name.fromString("example.")

internal fun dnsReply(
    query: ByteArray,
    code: Int = Rcode.NOERROR,
    ttl: Long = 3,
    empty: Boolean = false,
    addressSuffix: Byte = 5,
    cnameTtl: Long? = null,
    soaMinimum: Long = 2,
): ByteArray {
    val sent = Message(query)
    val question = sent.question
    val result = Message(sent.header.id)
    result.header.setFlag(Flags.QR.toInt())
    result.header.rcode = code
    result.addRecord(question, Section.QUESTION)
    if (empty) return result.toWire()
    val answerName = cnameTtl?.let {
        val canonical = Name.fromString("canonical.example.")
        result.addRecord(CNAMERecord(question.name, DClass.IN, it, canonical), Section.ANSWER)
        canonical
    } ?: question.name
    when (code) {
        Rcode.NOERROR -> if (question.type == Type.A) {
            result.addRecord(ARecord(answerName, DClass.IN, ttl,
                InetAddress.getByAddress(byteArrayOf(10, 0, 0, addressSuffix))), Section.ANSWER)
        } else {
            result.addRecord(AAAARecord(answerName, DClass.IN, ttl,
                InetAddress.getByAddress(ByteArray(16).also { it[0] = 0x20; it[15] = addressSuffix })), Section.ANSWER)
        }
        Rcode.NXDOMAIN -> result.addRecord(SOARecord(zone, DClass.IN, ttl, zone, zone,
            1, 1, 1, 1, soaMinimum), Section.AUTHORITY)
    }
    return result.toWire()
}
