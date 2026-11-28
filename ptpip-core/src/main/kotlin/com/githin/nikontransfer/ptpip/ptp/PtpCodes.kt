package com.githin.nikontransfer.ptpip.ptp

/**
 * PTP operation, response, event and format codes.
 *
 * Standard codes come from ISO 15740 (PTP 1.1). Nikon vendor codes were looked up in
 * libgphoto2 `camlibs/ptp2/ptp.h` (LGPL; used only as a reference, nothing copied).
 * Every vendor code is only ever used after checking that the camera lists it in
 * DeviceInfo.operationsSupported / eventsSupported.
 */
object OperationCode {
    const val GET_DEVICE_INFO = 0x1001
    const val OPEN_SESSION = 0x1002
    const val CLOSE_SESSION = 0x1003
    const val GET_STORAGE_IDS = 0x1004
    const val GET_STORAGE_INFO = 0x1005
    const val GET_NUM_OBJECTS = 0x1006
    const val GET_OBJECT_HANDLES = 0x1007
    const val GET_OBJECT_INFO = 0x1008
    const val GET_OBJECT = 0x1009
    const val GET_THUMB = 0x100A
    const val DELETE_OBJECT = 0x100B
    const val INITIATE_CAPTURE = 0x100E
    const val GET_DEVICE_PROP_DESC = 0x1014
    const val GET_DEVICE_PROP_VALUE = 0x1015
    const val SET_DEVICE_PROP_VALUE = 0x1016
    const val GET_PARTIAL_OBJECT = 0x101B

    // Nikon vendor extension (libgphoto2 ptp.h, PTP_OC_NIKON_*)
    /** No params, data-in: list of (u16 code, u32 param) events. */
    const val NIKON_GET_EVENT = 0x90C7
    const val NIKON_CHANGE_CAMERA_MODE = 0x90C2
    const val NIKON_GET_VENDOR_PROP_CODES = 0x90CA
    /** Newer bodies: events with a variable number of params. */
    const val NIKON_GET_EVENT_EX = 0x941C
    /** p1 handle; returns the 64-bit object size as data. */
    const val NIKON_GET_OBJECT_SIZE = 0x9421
    /** p1 handle, p2/p3 offset lo/hi, p4/p5 max size lo/hi; response r1/r2 = bytes sent lo/hi. */
    const val NIKON_GET_PARTIAL_OBJECT_EX = 0x9431

    private val names = mapOf(
        GET_DEVICE_INFO to "GetDeviceInfo",
        OPEN_SESSION to "OpenSession",
        CLOSE_SESSION to "CloseSession",
        GET_STORAGE_IDS to "GetStorageIDs",
        GET_STORAGE_INFO to "GetStorageInfo",
        GET_NUM_OBJECTS to "GetNumObjects",
        GET_OBJECT_HANDLES to "GetObjectHandles",
        GET_OBJECT_INFO to "GetObjectInfo",
        GET_OBJECT to "GetObject",
        GET_THUMB to "GetThumb",
        DELETE_OBJECT to "DeleteObject",
        INITIATE_CAPTURE to "InitiateCapture",
        GET_DEVICE_PROP_DESC to "GetDevicePropDesc",
        GET_DEVICE_PROP_VALUE to "GetDevicePropValue",
        SET_DEVICE_PROP_VALUE to "SetDevicePropValue",
        GET_PARTIAL_OBJECT to "GetPartialObject",
        NIKON_GET_EVENT to "Nikon.GetEvent",
        NIKON_CHANGE_CAMERA_MODE to "Nikon.ChangeCameraMode",
        NIKON_GET_VENDOR_PROP_CODES to "Nikon.GetVendorPropCodes",
        NIKON_GET_EVENT_EX to "Nikon.GetEventEx",
        NIKON_GET_OBJECT_SIZE to "Nikon.GetObjectSize",
        NIKON_GET_PARTIAL_OBJECT_EX to "Nikon.GetPartialObjectEx",
    )

    fun name(code: Int): String = names[code] ?: "Op(0x%04X)".format(code)
}

object ResponseCode {
    const val UNDEFINED = 0x2000
    const val OK = 0x2001
    const val GENERAL_ERROR = 0x2002
    const val SESSION_NOT_OPEN = 0x2003
    const val INVALID_TRANSACTION_ID = 0x2004
    const val OPERATION_NOT_SUPPORTED = 0x2005
    const val PARAMETER_NOT_SUPPORTED = 0x2006
    const val INCOMPLETE_TRANSFER = 0x2007
    const val INVALID_STORAGE_ID = 0x2008
    const val INVALID_OBJECT_HANDLE = 0x2009
    const val DEVICE_PROP_NOT_SUPPORTED = 0x200A
    const val INVALID_OBJECT_FORMAT_CODE = 0x200B
    const val STORE_FULL = 0x200C
    const val OBJECT_WRITE_PROTECTED = 0x200D
    const val STORE_READ_ONLY = 0x200E
    const val ACCESS_DENIED = 0x200F
    const val NO_THUMBNAIL_PRESENT = 0x2010
    const val SELF_TEST_FAILED = 0x2011
    const val PARTIAL_DELETION = 0x2012
    const val STORE_NOT_AVAILABLE = 0x2013
    const val SPECIFICATION_BY_FORMAT_UNSUPPORTED = 0x2014
    const val NO_VALID_OBJECT_INFO = 0x2015
    const val INVALID_CODE_FORMAT = 0x2016
    const val UNKNOWN_VENDOR_CODE = 0x2017
    const val CAPTURE_ALREADY_TERMINATED = 0x2018
    const val DEVICE_BUSY = 0x2019
    const val INVALID_PARENT_OBJECT = 0x201A
    const val INVALID_DEVICE_PROP_FORMAT = 0x201B
    const val INVALID_DEVICE_PROP_VALUE = 0x201C
    const val INVALID_PARAMETER = 0x201D
    const val SESSION_ALREADY_OPEN = 0x201E
    const val TRANSACTION_CANCELLED = 0x201F
    const val SPECIFICATION_OF_DESTINATION_UNSUPPORTED = 0x2020

    private val names = mapOf(
        UNDEFINED to "Undefined", OK to "OK", GENERAL_ERROR to "GeneralError",
        SESSION_NOT_OPEN to "SessionNotOpen", INVALID_TRANSACTION_ID to "InvalidTransactionID",
        OPERATION_NOT_SUPPORTED to "OperationNotSupported", PARAMETER_NOT_SUPPORTED to "ParameterNotSupported",
        INCOMPLETE_TRANSFER to "IncompleteTransfer", INVALID_STORAGE_ID to "InvalidStorageID",
        INVALID_OBJECT_HANDLE to "InvalidObjectHandle", DEVICE_PROP_NOT_SUPPORTED to "DevicePropNotSupported",
        INVALID_OBJECT_FORMAT_CODE to "InvalidObjectFormatCode", STORE_FULL to "StoreFull",
        OBJECT_WRITE_PROTECTED to "ObjectWriteProtected", STORE_READ_ONLY to "StoreReadOnly",
        ACCESS_DENIED to "AccessDenied", NO_THUMBNAIL_PRESENT to "NoThumbnailPresent",
        SELF_TEST_FAILED to "SelfTestFailed", PARTIAL_DELETION to "PartialDeletion",
        STORE_NOT_AVAILABLE to "StoreNotAvailable",
        SPECIFICATION_BY_FORMAT_UNSUPPORTED to "SpecificationByFormatUnsupported",
        NO_VALID_OBJECT_INFO to "NoValidObjectInfo", INVALID_CODE_FORMAT to "InvalidCodeFormat",
        UNKNOWN_VENDOR_CODE to "UnknownVendorCode", CAPTURE_ALREADY_TERMINATED to "CaptureAlreadyTerminated",
        DEVICE_BUSY to "DeviceBusy", INVALID_PARENT_OBJECT to "InvalidParentObject",
        INVALID_DEVICE_PROP_FORMAT to "InvalidDevicePropFormat", INVALID_DEVICE_PROP_VALUE to "InvalidDevicePropValue",
        INVALID_PARAMETER to "InvalidParameter", SESSION_ALREADY_OPEN to "SessionAlreadyOpen",
        TRANSACTION_CANCELLED to "TransactionCancelled",
        SPECIFICATION_OF_DESTINATION_UNSUPPORTED to "SpecificationOfDestinationUnsupported",
    )

    fun name(code: Int): String = names[code] ?: "Resp(0x%04X)".format(code)
}

object EventCode {
    const val CANCEL_TRANSACTION = 0x4001
    const val OBJECT_ADDED = 0x4002
    const val OBJECT_REMOVED = 0x4003
    const val STORE_ADDED = 0x4004
    const val STORE_REMOVED = 0x4005
    const val DEVICE_PROP_CHANGED = 0x4006
    const val OBJECT_INFO_CHANGED = 0x4007
    const val DEVICE_INFO_CHANGED = 0x4008
    const val REQUEST_OBJECT_TRANSFER = 0x4009
    const val STORE_FULL = 0x400A
    const val DEVICE_RESET = 0x400B
    const val STORAGE_INFO_CHANGED = 0x400C
    const val CAPTURE_COMPLETE = 0x400D
    const val UNREPORTED_STATUS = 0x400E

    // Nikon (libgphoto2 ptp.h, PTP_EC_Nikon_*)
    const val NIKON_OBJECT_ADDED_IN_SDRAM = 0xC101
    const val NIKON_CAPTURE_COMPLETE_REC_IN_SDRAM = 0xC102

    private val names = mapOf(
        CANCEL_TRANSACTION to "CancelTransaction", OBJECT_ADDED to "ObjectAdded",
        OBJECT_REMOVED to "ObjectRemoved", STORE_ADDED to "StoreAdded", STORE_REMOVED to "StoreRemoved",
        DEVICE_PROP_CHANGED to "DevicePropChanged", OBJECT_INFO_CHANGED to "ObjectInfoChanged",
        DEVICE_INFO_CHANGED to "DeviceInfoChanged", REQUEST_OBJECT_TRANSFER to "RequestObjectTransfer",
        STORE_FULL to "StoreFull", DEVICE_RESET to "DeviceReset", STORAGE_INFO_CHANGED to "StorageInfoChanged",
        CAPTURE_COMPLETE to "CaptureComplete", UNREPORTED_STATUS to "UnreportedStatus",
        NIKON_OBJECT_ADDED_IN_SDRAM to "Nikon.ObjectAddedInSDRAM",
        NIKON_CAPTURE_COMPLETE_REC_IN_SDRAM to "Nikon.CaptureCompleteRecInSdram",
    )

    fun name(code: Int): String = names[code] ?: "Event(0x%04X)".format(code)
}

/** PTP vendor extension IDs as reported in DeviceInfo.vendorExtensionId. */
object VendorExtension {
    const val EASTMAN_KODAK = 0x00000001L
    const val MICROSOFT = 0x00000006L
    const val NIKON = 0x0000000AL
    const val CANON = 0x0000000BL

    fun name(id: Long): String = when (id) {
        EASTMAN_KODAK -> "Kodak"
        MICROSOFT -> "Microsoft/MTP"
        NIKON -> "Nikon"
        CANON -> "Canon"
        else -> "0x%08X".format(id)
    }
}
