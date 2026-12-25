package com.advancedvirtualspace.virtualization.container

import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.util.ArrayDeque
import java.util.Deque
import java.util.zip.ZipFile

/**
 * Minimal, dependency-free reader for compiled (binary) AndroidManifest.xml.
 *
 * Extracts only what the platform needs from arbitrary APK files without
 * touching hidden framework APIs:
 *  - the package name and split name (to detect split APK sets),
 *  - the activity names with MAIN/LAUNCHER intent filters,
 *  - the custom Application class name.
 *
 * Binary XML format reference: frameworks/base/libs/androidfw/include/
 * androidfw/ResourceTypes.h (ResChunk_header, ResStringPool_header,
 * ResXMLTree_attrExt, ResXMLTree_attribute).
 *
 * NOTE: every multi-byte field in the AXML format is LITTLE-ENDIAN —
 * java.io.DataInputStream reads big-endian and must not be used here.
 */
object ManifestAxmlReader {

    private const val RES_STRING_POOL_TYPE = 0x0001
    private const val RES_XML_START_NAMESPACE_TYPE = 0x0100
    private const val RES_XML_END_NAMESPACE_TYPE = 0x0101
    private const val RES_XML_START_ELEMENT_TYPE = 0x0102
    private const val RES_XML_END_ELEMENT_TYPE = 0x0103

    private const val UTF8_FLAG = 1 shl 8
    private const val TYPE_STRING = 0x03

    private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"

    data class ParsedManifest(
        val packageName: String?,
        val splitName: String?,
        val isSplit: Boolean,
        val launcherActivities: List<String>,
        val activityNames: List<String>,
        val applicationName: String?
    )

    // ------------------------------------------------------------------
    // Little-endian primitive readers (the AXML format is LE end to end)
    // ------------------------------------------------------------------

    private fun leU16(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)

    private fun leU32(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or
            ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or
            ((b[off + 3].toInt() and 0xFF) shl 24)

    private fun u16At(b: ByteArray, off: Int): Int {
        if (off < 0 || off + 2 > b.size) throw EOFException()
        return leU16(b, off)
    }

    private fun u32At(b: ByteArray, off: Int): Int {
        if (off < 0 || off + 4 > b.size) throw EOFException()
        return leU32(b, off)
    }

    fun parseFromApk(apkFile: File): ParsedManifest {
        ZipFile(apkFile).use { zip ->
            val entry = zip.getEntry("AndroidManifest.xml")
                ?: throw IllegalArgumentException("APK has no AndroidManifest.xml: $apkFile")
            return zip.getInputStream(entry).use { parse(it) }
        }
    }

    fun parse(input: InputStream): ParsedManifest {
        val bytes = input.readBytes()
        if (bytes.size < 8) throw EOFException("manifest too small")

        // File header: ResChunk_header{u16 type=0x0003, u16 headerSize, u32 size}
        val fileHeaderSize = u16At(bytes, 2)
        val fileSize = u32At(bytes, 4)
        if (fileSize > bytes.size) throw EOFException("truncated manifest")

        var strings: Array<String> = emptyArray()
        // Active namespace prefix -> uri mapping.
        val nsByPrefix = HashMap<String, String>()

        var packageName: String? = null
        var splitName: String? = null
        var applicationName: String? = null
        val activityNames = mutableListOf<String>()

        // Intent-filter bookkeeping while descending the tree.
        val elementPath: Deque<String> = ArrayDeque()
        var currentActivity: String? = null
        var filterHasMain = false
        var filterHasLauncher = false
        val launchers = mutableListOf<String>()

        var offset = 8
        while (offset + 8 <= fileSize) {
            val chunkType = u16At(bytes, offset)
            val chunkHeaderSize = u16At(bytes, offset + 2)
            val chunkSize = u32At(bytes, offset + 4)
            if (chunkSize <= 0 || offset + chunkSize > fileSize) break

            when (chunkType) {
                RES_STRING_POOL_TYPE -> {
                    strings = readStringPool(bytes, offset, chunkSize)
                }

                RES_XML_START_NAMESPACE_TYPE -> {
                    val base = offset + chunkHeaderSize
                    val prefix = strings.getOrNull(u32At(bytes, base)) ?: ""
                    val uri = strings.getOrNull(u32At(bytes, base + 4)) ?: ""
                    nsByPrefix[prefix] = uri
                }

                RES_XML_END_NAMESPACE_TYPE -> {
                    // removal handled lazily below
                }

                RES_XML_START_ELEMENT_TYPE -> {
                    val element = readStartElement(
                        bytes, offset, chunkHeaderSize, strings, nsByPrefix
                    )
                    if (element != null) {
                        when (element.name) {
                            "manifest" -> {
                                element.attr["package"]?.let { packageName = it }
                                element.attr["split"]?.let { splitName = it }
                            }
                            "application" -> {
                                element.attr["name"]?.let { applicationName = it }
                            }
                            "activity", "activity-alias" -> {
                                val raw = element.attr["name"]
                                if (raw != null) {
                                    val full = resolveClassName(raw, packageName)
                                    activityNames += full
                                    currentActivity = full
                                    // activity-alias targets need android:targetActivity,
                                    // but launching the alias itself is what apps do;
                                    // alias has no code, resolve to target for launch.
                                    val target = element.attr["targetActivity"]
                                    if (target != null) {
                                        currentActivity = resolveClassName(target, packageName)
                                    }
                                }
                            }
                            "intent-filter" -> {
                                filterHasMain = false
                                filterHasLauncher = false
                            }
                            "action" -> {
                                if (element.attr["name"] == "android.intent.action.MAIN") {
                                    filterHasMain = true
                                }
                            }
                            "category" -> {
                                if (element.attr["name"] == "android.intent.category.LAUNCHER") {
                                    filterHasLauncher = true
                                }
                            }
                        }
                        elementPath.push(element.name)
                    }
                }

                RES_XML_END_ELEMENT_TYPE -> {
                    val base = offset + chunkHeaderSize
                    // ResXMLTree_node ends with endElemExt{ns u32, name u32}
                    val nameIdx = u32At(bytes, base + 4)
                    val closing = strings.getOrNull(nameIdx) ?: ""
                    if (closing == "intent-filter") {
                        if (filterHasMain && filterHasLauncher && currentActivity != null) {
                            if (launchers.none { it == currentActivity }) {
                                launchers += currentActivity!!
                            }
                        }
                        filterHasMain = false
                        filterHasLauncher = false
                    } else if (closing == "activity" || closing == "activity-alias") {
                        currentActivity = null
                    }
                    elementPath.poll()
                }
            }
            offset += chunkSize
        }

        return ParsedManifest(
            packageName = packageName,
            splitName = splitName,
            isSplit = splitName != null,
            launcherActivities = launchers,
            activityNames = activityNames,
            applicationName = applicationName
        )
    }

    private class StartElement(
        val name: String,
        val attr: Map<String, String>
    )

    private fun readStartElement(
        bytes: ByteArray,
        chunkOffset: Int,
        headerSize: Int,
        strings: Array<String>,
        nsByPrefix: Map<String, String>
    ): StartElement? {
        val base = chunkOffset + headerSize
        // headerSize covers the chunk header + node ext (lineNumber, comment),
        // so attrExt starts right at base: {ns u32, name u32, attributeStart u16,
        // attributeSize u16, attributeCount u16, idIndex u16,
        // classIndex u16, styleIndex u16}
        val nameIdx = u32At(bytes, base + 4)
        val attributeStart = u16At(bytes, base + 8)
        val attributeSize = u16At(bytes, base + 10)
        val attributeCount = u16At(bytes, base + 12)

        val name = strings.getOrNull(nameIdx) ?: return null
        val attrs = LinkedHashMap<String, String>()

        // attributeStart is relative to the start of ResXMLTree_attrExt,
        // which begins at chunkOffset + headerSize.
        val attrsBase = base + attributeStart
        for (i in 0 until attributeCount) {
            val p = attrsBase + i * attributeSize
            // ResXMLTree_attribute{ns u32, name u32, rawValue u32,
            // typedValue(size u16, res0 u8, dataType u8, data u32)}
            val attrNsIdx = u32At(bytes, p)
            val attrNameIdx = u32At(bytes, p + 4)
            val rawValueIdx = u32At(bytes, p + 8)
            val dataType = bytes[p + 15].toInt() and 0xFF
            val data = u32At(bytes, p + 16)

            val attrName = strings.getOrNull(attrNameIdx) ?: continue
            val nsUri = if (attrNsIdx != -1) strings.getOrNull(attrNsIdx) else null
            val isAndroidNs = nsUri == null || nsUri == ANDROID_NS ||
                nsByPrefix.values.any { it == ANDROID_NS && it == nsUri }

            val value: String? = when {
                rawValueIdx != -1 -> strings.getOrNull(rawValueIdx)
                dataType == TYPE_STRING -> strings.getOrNull(data)
                else -> null
            }
            if (value != null && (isAndroidNs || nsUri == null)) {
                attrs[attrName] = value
            }
        }
        return StartElement(name, attrs)
    }

    private fun readStringPool(bytes: ByteArray, chunkOffset: Int, chunkSize: Int): Array<String> {
        // ResStringPool_header follows the 8-byte chunk header:
        // {stringCount, styleCount, flags, stringsStart, stylesStart} u32 each.
        val stringCount = u32At(bytes, chunkOffset + 8)
        val flags = u32At(bytes, chunkOffset + 16)
        val stringsStart = u32At(bytes, chunkOffset + 20)

        val isUtf8 = (flags and UTF8_FLAG) != 0
        val offsets = IntArray(stringCount)
        for (i in 0 until stringCount) {
            offsets[i] = u32At(bytes, chunkOffset + 28 + i * 4)
        }

        val poolStart = chunkOffset + stringsStart
        fun strAt(offset: Int): String {
            var pos = poolStart + offset
            if (isUtf8) {
                var len = bytes[pos].toInt() and 0xFF
                if (len and 0x80 != 0) {
                    len = ((len and 0x7F) shl 8) or (bytes[pos + 1].toInt() and 0xFF)
                    pos += 1
                }
                pos += 1
                var byteLen = bytes[pos].toInt() and 0xFF
                if (byteLen and 0x80 != 0) {
                    byteLen = ((byteLen and 0x7F) shl 8) or (bytes[pos + 1].toInt() and 0xFF)
                    pos += 1
                }
                pos += 1
                return String(bytes, pos, byteLen, Charsets.UTF_8)
            } else {
                var len = ((bytes[pos + 1].toInt() and 0xFF) shl 8) or
                    (bytes[pos].toInt() and 0xFF)
                if (len and 0x8000 != 0) {
                    len = ((len and 0x7FFF) shl 16) or
                        (((bytes[pos + 3].toInt() and 0xFF) shl 8) or
                            (bytes[pos + 2].toInt() and 0xFF))
                    pos += 2
                }
                pos += 2
                val sb = StringBuilder(len)
                for (i in 0 until len) {
                    val c = (bytes[pos + i * 2].toInt() and 0xFF) or
                        ((bytes[pos + i * 2 + 1].toInt() and 0xFF) shl 8)
                    sb.append(c.toChar())
                }
                return sb.toString()
            }
        }

        return Array(stringCount) { i ->
            runCatching { strAt(offsets[i]) }.getOrDefault("")
        }
    }

    /** Class name resolution per manifest conventions. */
    fun resolveClassName(raw: String, pkg: String?): String {
        val p = pkg ?: return raw
        return when {
            raw.startsWith(".") -> p + raw
            raw.contains(".") -> raw
            else -> "$p.$raw"
        }
    }
}
