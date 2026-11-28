package com.githin.nikontransfer.ptpip.ptp

import com.githin.nikontransfer.ptpip.codec.ByteWriter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DeviceInfoTest {
    private val sample = DeviceInfo(
        standardVersion = 100,
        vendorExtensionId = VendorExtension.NIKON,
        vendorExtensionVersion = 100,
        vendorExtensionDesc = "microsoft.com: 1.0",
        functionalMode = 0,
        operationsSupported = listOf(0x1001, 0x1002, OperationCode.NIKON_GET_PARTIAL_OBJECT_EX),
        eventsSupported = listOf(0x4002),
        devicePropertiesSupported = listOf(0x5001),
        captureFormats = listOf(0x3801),
        imageFormats = listOf(0x3801, 0x3000),
        manufacturer = "Nikon Corporation",
        model = "Z 8",
        deviceVersion = "V2.10",
        serialNumber = "1234567",
    )

    @Test
    fun `round trip`() {
        assertEquals(sample, DeviceInfo.decode(sample.encode()))
    }

    @Test
    fun `Nikon detection falls back to manufacturer`() {
        val mtp = sample.copy(vendorExtensionId = VendorExtension.MICROSOFT)
        assertTrue(mtp.isNikon)
        assertTrue(mtp.supportsOperation(OperationCode.NIKON_GET_PARTIAL_OBJECT_EX))
    }

    @Test
    fun `missing trailing strings are tolerated`() {
        val truncated = ByteWriter()
            .u16(100).u32(VendorExtension.NIKON).u16(100).ptpString("").u16(0)
            .u16Array(listOf(0x1001)).u16Array(emptyList()).u16Array(emptyList())
            .u16Array(emptyList()).u16Array(emptyList())
            .ptpString("Nikon")
            .toByteArray()
        val di = DeviceInfo.decode(truncated)
        assertEquals("Nikon", di.manufacturer)
        assertEquals("", di.model)
    }

    @Test
    fun `describe mentions model and 64-bit support`() {
        val text = sample.describe()
        assertTrue("Z 8" in text)
        assertTrue("GetPartialObjectEx (64-bit) : yes" in text)
    }
}
