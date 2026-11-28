package com.githin.nikontransfer.ptpip.ptp

import com.githin.nikontransfer.ptpip.codec.ByteReader
import com.githin.nikontransfer.ptpip.codec.ByteWriter

/** The DeviceInfo dataset (ISO 15740 section 5.5.1), returned by GetDeviceInfo. */
data class DeviceInfo(
    val standardVersion: Int,
    val vendorExtensionId: Long,
    val vendorExtensionVersion: Int,
    val vendorExtensionDesc: String,
    val functionalMode: Int,
    val operationsSupported: List<Int>,
    val eventsSupported: List<Int>,
    val devicePropertiesSupported: List<Int>,
    val captureFormats: List<Int>,
    val imageFormats: List<Int>,
    val manufacturer: String,
    val model: String,
    val deviceVersion: String,
    val serialNumber: String,
) {
    /**
     * Nikon bodies sometimes report the Microsoft/MTP vendor extension rather than Nikon's.
     * libgphoto2 handles this by also checking the manufacturer string, and so do we.
     */
    val isNikon: Boolean
        get() = vendorExtensionId == VendorExtension.NIKON ||
            manufacturer.contains("Nikon", ignoreCase = true)

    fun supportsOperation(code: Int) = code in operationsSupported
    fun supportsEvent(code: Int) = code in eventsSupported

    fun encode(): ByteArray = ByteWriter(256)
        .u16(standardVersion)
        .u32(vendorExtensionId)
        .u16(vendorExtensionVersion)
        .ptpString(vendorExtensionDesc)
        .u16(functionalMode)
        .u16Array(operationsSupported)
        .u16Array(eventsSupported)
        .u16Array(devicePropertiesSupported)
        .u16Array(captureFormats)
        .u16Array(imageFormats)
        .ptpString(manufacturer)
        .ptpString(model)
        .ptpString(deviceVersion)
        .ptpString(serialNumber)
        .toByteArray()

    /** Multi-line human readable dump, used by `probe`. */
    fun describe(): String = buildString {
        appendLine("Manufacturer      : $manufacturer")
        appendLine("Model             : $model")
        appendLine("Device version    : $deviceVersion")
        appendLine("Serial number     : $serialNumber")
        appendLine("PTP version       : %d.%02d".format(standardVersion / 100, standardVersion % 100))
        appendLine("Vendor extension  : ${VendorExtension.name(vendorExtensionId)} v$vendorExtensionVersion \"$vendorExtensionDesc\"")
        appendLine("Functional mode   : 0x%04X".format(functionalMode))
        appendLine("Operations (${operationsSupported.size}):")
        operationsSupported.sorted().forEach { appendLine("  0x%04X  %s".format(it, OperationCode.name(it))) }
        appendLine("Events (${eventsSupported.size}):")
        eventsSupported.sorted().forEach { appendLine("  0x%04X  %s".format(it, EventCode.name(it))) }
        appendLine("Device properties (${devicePropertiesSupported.size}): " +
            devicePropertiesSupported.sorted().joinToString(" ") { "%04X".format(it) })
        appendLine("Capture formats   : " + captureFormats.joinToString(" ") { ObjectFormat.name(it) })
        appendLine("Image formats     : " + imageFormats.joinToString(" ") { ObjectFormat.name(it) })
        appendLine("Nikon extensions  :")
        appendLine("  GetPartialObjectEx (64-bit) : " + yesNo(supportsOperation(OperationCode.NIKON_GET_PARTIAL_OBJECT_EX)))
        appendLine("  GetObjectSize (64-bit)      : " + yesNo(supportsOperation(OperationCode.NIKON_GET_OBJECT_SIZE)))
        appendLine("  GetEvent / GetEventEx       : " + yesNo(supportsOperation(OperationCode.NIKON_GET_EVENT)) +
            " / " + yesNo(supportsOperation(OperationCode.NIKON_GET_EVENT_EX)))
    }

    private fun yesNo(b: Boolean) = if (b) "yes" else "no"

    companion object {
        fun decode(data: ByteArray): DeviceInfo {
            val r = ByteReader(data)
            val standardVersion = r.u16()
            val vendorExtensionId = r.u32()
            val vendorExtensionVersion = r.u16()
            val vendorExtensionDesc = r.ptpString()
            val functionalMode = r.u16()
            val ops = r.u16Array()
            val events = r.u16Array()
            val props = r.u16Array()
            val capture = r.u16Array()
            val image = r.u16Array()
            // Some cameras truncate trailing strings; tolerate that rather than failing the probe.
            fun optString() = if (r.remaining > 0) r.ptpString() else ""
            return DeviceInfo(
                standardVersion, vendorExtensionId, vendorExtensionVersion, vendorExtensionDesc,
                functionalMode, ops, events, props, capture, image,
                manufacturer = optString(),
                model = optString(),
                deviceVersion = optString(),
                serialNumber = optString(),
            )
        }
    }
}

/**
 * Object format codes (ISO 15740 section 6.2 plus MTP), checked against libgphoto2 ptp.h.
 *
 * Nikon reports NEF/NRW files as [UNDEFINED] (0x3000), so the app classifies files by
 * extension, not by format code. The Z8's codes for HEIF and N-RAW video are not
 * documented anywhere we found; `probe`/`ls` logs from a real camera will show them.
 */
object ObjectFormat {
    const val UNDEFINED = 0x3000
    const val ASSOCIATION = 0x3001
    const val SCRIPT = 0x3002
    const val TEXT = 0x3004
    const val WAV = 0x3008
    const val MP3 = 0x3009
    const val AVI = 0x300A
    const val MPEG = 0x300B
    const val QUICKTIME = 0x300D
    const val UNDEFINED_IMAGE = 0x3800
    const val EXIF_JPEG = 0x3801
    const val TIFF_EP = 0x3802
    const val BMP = 0x3804
    const val PNG = 0x380B
    const val TIFF = 0x380D
    const val JP2 = 0x380F
    const val DNG = 0x3811
    const val MTP_MP4 = 0xB982
    const val MTP_3GP = 0xB984

    private val names = mapOf(
        UNDEFINED to "Undefined", ASSOCIATION to "Association(folder)", SCRIPT to "Script", TEXT to "Text",
        WAV to "WAV", MP3 to "MP3", AVI to "AVI", MPEG to "MPEG", QUICKTIME to "QuickTime",
        UNDEFINED_IMAGE to "UndefinedImage", EXIF_JPEG to "JPEG", TIFF_EP to "TIFF/EP", BMP to "BMP",
        PNG to "PNG", TIFF to "TIFF", JP2 to "JP2", DNG to "DNG", MTP_MP4 to "MP4", MTP_3GP to "3GP",
    )

    fun name(code: Int): String = names[code] ?: "0x%04X".format(code)
}
