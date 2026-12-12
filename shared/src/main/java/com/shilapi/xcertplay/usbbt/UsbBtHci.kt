package com.shilapi.xcertplay.usbbt

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.util.Log
import com.shilapi.xcertplay.usbbt.HciProtocol.MAX_EVENT_PACKET_SIZE
import com.shilapi.xcertplay.usbbt.HciProtocol.OP_READ_BD_ADDR
import com.shilapi.xcertplay.usbbt.HciProtocol.OP_READ_BUFFER_SIZE
import com.shilapi.xcertplay.usbbt.HciProtocol.OP_READ_INQUIRY_RESPONSE_TX_POWER
import com.shilapi.xcertplay.usbbt.HciProtocol.OP_READ_LOCAL_FEATURES
import com.shilapi.xcertplay.usbbt.HciProtocol.OP_READ_LOCAL_VERSION
import com.shilapi.xcertplay.usbbt.HciProtocol.OP_RESET
import com.shilapi.xcertplay.usbbt.HciProtocol.OP_SET_EVENT_MASK
import com.shilapi.xcertplay.usbbt.HciProtocol.OP_WRITE_CLASS_OF_DEVICE
import com.shilapi.xcertplay.usbbt.HciProtocol.OP_WRITE_DEFAULT_LINK_POLICY
import com.shilapi.xcertplay.usbbt.HciProtocol.OP_WRITE_EXTENDED_INQUIRY_RESPONSE
import com.shilapi.xcertplay.usbbt.HciProtocol.OP_WRITE_INQUIRY_MODE
import com.shilapi.xcertplay.usbbt.HciProtocol.OP_WRITE_INQUIRY_SCAN_TYPE
import com.shilapi.xcertplay.usbbt.HciProtocol.OP_WRITE_LOCAL_NAME
import com.shilapi.xcertplay.usbbt.HciProtocol.OP_WRITE_AUTHENTICATION_ENABLE
import com.shilapi.xcertplay.usbbt.HciProtocol.OP_WRITE_PAGE_SCAN_TYPE
import com.shilapi.xcertplay.usbbt.HciProtocol.OP_WRITE_INQUIRY_SCAN_ACTIVITY
import com.shilapi.xcertplay.usbbt.HciProtocol.OP_WRITE_PAGE_SCAN_ACTIVITY
import com.shilapi.xcertplay.usbbt.HciProtocol.OP_WRITE_SCAN_ENABLE
import com.shilapi.xcertplay.usbbt.HciProtocol.OP_WRITE_SIMPLE_PAIRING_MODE
import com.shilapi.xcertplay.usbbt.HciProtocol.SCAN_INQUIRY_AND_PAGE
import com.shilapi.xcertplay.usbbt.HciProtocol.USB_BT_CONTROL_REQUEST
import com.shilapi.xcertplay.usbbt.HciProtocol.USB_BT_REQ_TYPE_CLASS_INTERFACE_OUT
import com.shilapi.xcertplay.usbbt.HciProtocol.USB_CLASS_WIRELESS_CONTROLLER
import com.shilapi.xcertplay.usbbt.HciProtocol.USB_PROTOCOL_BLUETOOTH
import com.shilapi.xcertplay.usbbt.HciProtocol.USB_SUBCLASS_RF
import com.shilapi.xcertplay.usbbt.HciProtocol.encodeLocalName
import com.shilapi.xcertplay.usbbt.HciProtocol.encodeSetEventMask
import com.shilapi.xcertplay.usbbt.HciProtocol.encodeWriteClassOfDevice
import com.shilapi.xcertplay.usbbt.HciProtocol.encodeWriteDefaultLinkPolicy
import com.shilapi.xcertplay.usbbt.HciProtocol.encodeWriteExtendedInquiryResponse
import com.shilapi.xcertplay.usbbt.HciProtocol.encodeWriteInquiryMode
import com.shilapi.xcertplay.usbbt.HciProtocol.encodeWriteScanActivity
import com.shilapi.xcertplay.usbbt.HciProtocol.encodeWriteScanType
import com.shilapi.xcertplay.usbbt.HciProtocol.parseBdAddr
import com.shilapi.xcertplay.usbbt.HciProtocol.parseBufferSize
import com.shilapi.xcertplay.usbbt.HciProtocol.parseEvent

/**
 * HCI transport for a USB Bluetooth dongle (Phase 2).
 *
 * Mapping (Bluetooth Core Spec Vol 4, Part B):
 * - HCI commands  -> USB control transfer on endpoint 0
 *                     (bmRequestType=0x20, bRequest=0, wValue=0, wIndex=interface)
 * - HCI events    -> interrupt IN endpoint
 * - ACL data      -> bulk IN / bulk OUT endpoints
 *
 * Every public method blocks the calling thread; call from a background thread.
 * Create via [open]; always [close] when done.
 *
 * Clean-room: transport mapping and init sequence derived from the public
 * Bluetooth specification only.
 */
class UsbBtHci private constructor(
    val device: UsbDevice,
    private val connection: UsbDeviceConnection,
    private val btInterface: UsbInterface?,
    private val interfaceId: Int,
    private val eventEndpoint: UsbEndpoint?,
    private val eventEpAddr: Int,
    private val aclInEndpoint: UsbEndpoint?,
    private val aclInEpAddr: Int,
    private val aclOutEndpoint: UsbEndpoint?,
    private val aclOutEpAddr: Int,
) : AutoCloseable {

    sealed class HciResult<out T> {
        data class Ok<T>(val value: T) : HciResult<T>()
        data class Failed(val reason: String) : HciResult<Nothing>()
    }

    data class InitResult(
        val bdAddr: String?,
        val bufferSize: HciProtocol.BufferSize?,
        val steps: List<String>,
        val advertisingName: String = "",
    )

    companion object {
        private const val TAG = "UsbBtHci"
        private const val DEFAULT_COMMAND_TIMEOUT_MS = 2_000

        @Volatile
        var lastOpenError: String? = null

        fun open(usbManager: UsbManager, device: UsbDevice): UsbBtHci? {
            lastOpenError = null
            val btInterface = findBluetoothInterface(device)
            val connection = usbManager.openDevice(device)
                ?: run {
                    lastOpenError = "openDevice=null"
                    Log.w(TAG, "openDevice failed")
                    return null
                }
            var opened: UsbBtHci? = null
            try {
                if (btInterface != null) {
                    var claimed = connection.claimInterface(btInterface, true)
                    if (!claimed) {
                        if (device.configurationCount > 0) {
                            runCatching { connection.setConfiguration(device.getConfiguration(0)) }
                        }
                        claimed = connection.claimInterface(btInterface, true)
                        if (!claimed) {
                            lastOpenError = "claim_fail(if=${btInterface.id},cnt=${device.interfaceCount})"
                            Log.w(TAG, "claimInterface failed: $lastOpenError")
                            return null
                        }
                    }
                    val endpoints = findEndpoints(btInterface)
                    if (endpoints == null) {
                        lastOpenError = "no_ep(if=${btInterface.id},ep=${btInterface.endpointCount})"
                        Log.w(TAG, "missing interrupt/bulk endpoints: $lastOpenError")
                        return null
                    }
                    val haltStatus = UsbNativeReset.clearEndpointHalts(
                        connection,
                        endpoints.event.address,
                        endpoints.aclIn.address,
                        endpoints.aclOut.address,
                    )
                    Log.i(
                        TAG,
                        "HCI opened: interface=${btInterface.id} " +
                            "evtEp=0x${endpoints.event.address.toString(16)} " +
                            "aclIn=0x${endpoints.aclIn.address.toString(16)} " +
                            "aclOut=0x${endpoints.aclOut.address.toString(16)} halts=$haltStatus",
                    )
                    opened = UsbBtHci(
                        device = device,
                        connection = connection,
                        btInterface = btInterface,
                        interfaceId = btInterface.id,
                        eventEndpoint = endpoints.event,
                        eventEpAddr = endpoints.event.address,
                        aclInEndpoint = endpoints.aclIn,
                        aclInEpAddr = endpoints.aclIn.address,
                        aclOutEndpoint = endpoints.aclOut,
                        aclOutEpAddr = endpoints.aclOut.address,
                    )
                } else {
                    val rawClaim = UsbNativeReset.activateConfigAndClaimInterface0(connection)
                    if (!rawClaim.contains("claim0=0")) {
                        lastOpenError = "raw_claim_fail(cnt=${device.interfaceCount},$rawClaim)"
                        Log.w(TAG, "raw usbfs claim failed: $lastOpenError")
                        return null
                    }
                    val rawEps = resolveRawBluetoothEndpoints(connection)
                    val haltStatus = UsbNativeReset.clearEndpointHalts(
                        connection,
                        rawEps.eventAddr,
                        rawEps.aclInAddr,
                        rawEps.aclOutAddr,
                    )
                    Log.i(
                        TAG,
                        "HCI opened via raw usbfs ($rawClaim): interface=${rawEps.interfaceId} " +
                            "evtEp=0x${rawEps.eventAddr.toString(16)} " +
                            "aclIn=0x${rawEps.aclInAddr.toString(16)} " +
                            "aclOut=0x${rawEps.aclOutAddr.toString(16)} halts=$haltStatus",
                    )
                    opened = UsbBtHci(
                        device = device,
                        connection = connection,
                        btInterface = null,
                        interfaceId = rawEps.interfaceId,
                        eventEndpoint = null,
                        eventEpAddr = rawEps.eventAddr,
                        aclInEndpoint = null,
                        aclInEpAddr = rawEps.aclInAddr,
                        aclOutEndpoint = null,
                        aclOutEpAddr = rawEps.aclOutAddr,
                    )
                }
            } catch (t: Throwable) {
                lastOpenError = "open_ex:${t.javaClass.simpleName}"
                Log.w(TAG, "open failed", t)
            } finally {
                if (opened == null) {
                    if (btInterface != null) {
                        runCatching { connection.releaseInterface(btInterface) }
                    }
                    runCatching { connection.close() }
                }
            }
            return opened
        }

        fun resetDeviceViaIoctl(usbManager: UsbManager, device: UsbDevice): Pair<Boolean, String> {
            val connection = usbManager.openDevice(device)
                ?: return false to "openDevice=null"
            return try {
                val btInterface = findBluetoothInterface(device)
                if (btInterface != null) {
                    runCatching { connection.claimInterface(btInterface, true) }
                    runCatching { connection.releaseInterface(btInterface) }
                }
                val rc = UsbNativeReset.resetConnection(connection)
                val ok = (rc == 0 || rc == -19)
                ok to "ioctl_reset=$rc"
            } finally {
                runCatching { connection.close() }
            }
        }

        private data class Endpoints(
            val event: UsbEndpoint,
            val aclIn: UsbEndpoint,
            val aclOut: UsbEndpoint,
        )

        private data class RawEndpoints(
            val interfaceId: Int,
            val eventAddr: Int,
            val aclInAddr: Int,
            val aclOutAddr: Int,
        )

        private fun resolveRawBluetoothEndpoints(connection: UsbDeviceConnection): RawEndpoints {
            val desc = ByteArray(255)
            val n = UsbNativeReset.controlTransfer(
                connection = connection,
                requestType = 0x80,
                request = 0x06,
                value = 0x0200,
                index = 0,
                buffer = desc,
                offset = 0,
                length = desc.size,
                timeoutMillis = 1_000,
            )
            if (n >= 9) {
                var pos = 0
                var currentIf = 0
                var inBtIf = false
                var evt = -1
                var aclIn = -1
                var aclOut = -1
                while (pos + 2 <= n) {
                    val len = desc[pos].toInt() and 0xFF
                    val type = desc[pos + 1].toInt() and 0xFF
                    if (len < 2 || pos + len > n) break
                    if (type == 0x04 && len >= 9) {
                        if (inBtIf && evt != -1 && aclIn != -1 && aclOut != -1) break
                        currentIf = desc[pos + 2].toInt() and 0xFF
                        val ifClass = desc[pos + 5].toInt() and 0xFF
                        val ifSub = desc[pos + 6].toInt() and 0xFF
                        val ifProto = desc[pos + 7].toInt() and 0xFF
                        inBtIf = (currentIf == 0) ||
                            (ifClass == USB_CLASS_WIRELESS_CONTROLLER &&
                                ifSub == USB_SUBCLASS_RF &&
                                ifProto == USB_PROTOCOL_BLUETOOTH)
                        if (inBtIf) {
                            evt = -1
                            aclIn = -1
                            aclOut = -1
                        }
                    } else if (type == 0x05 && len >= 7 && inBtIf) {
                        val epAddr = desc[pos + 2].toInt() and 0xFF
                        val attrs = desc[pos + 3].toInt() and 0x03
                        val isIn = (epAddr and 0x80) != 0
                        if (attrs == 0x03 && isIn && evt == -1) evt = epAddr
                        if (attrs == 0x02 && isIn && aclIn == -1) aclIn = epAddr
                        if (attrs == 0x02 && !isIn && aclOut == -1) aclOut = epAddr
                    }
                    pos += len
                }
                if (evt != -1 && aclIn != -1 && aclOut != -1) {
                    return RawEndpoints(currentIf, evt, aclIn, aclOut)
                }
            }
            return RawEndpoints(interfaceId = 0, eventAddr = 0x81, aclInAddr = 0x82, aclOutAddr = 0x02)
        }

        private fun findBluetoothInterface(device: UsbDevice): UsbInterface? {
            for (i in 0 until device.interfaceCount) {
                val intf = device.getInterface(i)
                if (intf.interfaceClass == USB_CLASS_WIRELESS_CONTROLLER &&
                    intf.interfaceSubclass == USB_SUBCLASS_RF &&
                    intf.interfaceProtocol == USB_PROTOCOL_BLUETOOTH
                ) {
                    return intf
                }
            }
            return if (device.interfaceCount > 0) device.getInterface(0) else null
        }

        private fun findEndpoints(intf: UsbInterface): Endpoints? {
            var event: UsbEndpoint? = null
            var aclIn: UsbEndpoint? = null
            var aclOut: UsbEndpoint? = null
            for (i in 0 until intf.endpointCount) {
                val ep = intf.getEndpoint(i)
                val isIn = ep.direction == UsbConstants.USB_DIR_IN
                when (ep.type) {
                    UsbConstants.USB_ENDPOINT_XFER_INT -> if (isIn && event == null) event = ep
                    UsbConstants.USB_ENDPOINT_XFER_BULK -> {
                        if (isIn && aclIn == null) aclIn = ep
                        if (!isIn && aclOut == null) aclOut = ep
                    }
                    else -> { }
                }
            }
            val e = event ?: return null
            val inEp = aclIn ?: return null
            val outEp = aclOut ?: return null
            return Endpoints(e, inEp, outEp)
        }
    }

    private val dispatcher = HciEventDispatcher(
        readEvent = { timeoutMs ->
            val bytes = ByteArray(MAX_EVENT_PACKET_SIZE)
            val read = if (eventEndpoint != null) {
                connection.bulkTransfer(eventEndpoint, bytes, bytes.size, timeoutMs)
            } else {
                UsbNativeReset.bulkTransfer(connection, eventEpAddr, bytes, 0, bytes.size, timeoutMs)
            }
            if (read > 0) parseEvent(bytes, read) else null
        },
        writeCommand = { payload, timeoutMs ->
            if (btInterface != null) {
                connection.controlTransfer(
                    USB_BT_REQ_TYPE_CLASS_INTERFACE_OUT, USB_BT_CONTROL_REQUEST,
                    0, interfaceId, payload, payload.size, timeoutMs,
                )
            } else {
                UsbNativeReset.controlTransfer(
                    connection,
                    USB_BT_REQ_TYPE_CLASS_INTERFACE_OUT, USB_BT_CONTROL_REQUEST,
                    0, interfaceId, payload, 0, payload.size, timeoutMs,
                )
            }
        },
    )

    /** Wait for Command Complete, or Command Status for asynchronous link commands. */
    fun sendCommand(
        opcode: Int,
        params: ByteArray = byteArrayOf(),
        timeoutMs: Int = DEFAULT_COMMAND_TIMEOUT_MS,
    ): HciResult<ByteArray> = dispatcher.sendCommand(opcode, params, timeoutMs).fold(
        onSuccess = { HciResult.Ok(it) },
        onFailure = { HciResult.Failed(it.message ?: it.javaClass.simpleName) },
    )

    /**
     * Minimal bring-up so the dongle becomes usable and discoverable:
     * Reset -> Read_Local_Version -> Read_BD_ADDR -> Read_Buffer_Size ->
     * Write_Scan_Enable(inquiry+page) -> Write_Local_Name.
     *
     * Each step runs through [UsbBtTiming] with per-step timeout + retry and
     * exponential backoff (see that file for the public references behind the
     * policy values). Per-step durations are recorded into [InitResult.steps]
     * for diagnostics. HCI_Reset is awaited via its Command Complete â€” never
     * a hard-coded sleep.
     */
    fun initialize(
        localName: String = "DiPlay",
        firmwareLoader: UsbBtFirmwareLoader? = null,
    ): HciResult<InitResult> {
        val steps = mutableListOf<String>()
        val timings = mutableListOf<UsbBtTiming.StepTiming>()
        fun step(text: String) {
            steps.add(text)
            Log.i(TAG, text)
        }

        fun timed(
            name: String,
            policy: UsbBtTiming.RetryPolicy,
            opcode: Int,
            params: ByteArray = byteArrayOf(),
        ): HciResult<ByteArray> {
            val (result, timing) = UsbBtTiming.runTimed<ByteArray>(name, policy) { timeout ->
                when (val r = sendCommand(opcode, params, timeout)) {
                    is HciResult.Ok -> Result.success(r.value)
                    is HciResult.Failed -> Result.failure(RuntimeException(r.reason))
                }
            }
            timings.add(timing)
            step(
                "$name: ${if (timing.success) "OK" else "FAIL"} " +
                    "${timing.durationMs}ms attempts=${timing.attempts}" +
                    (timing.lastError?.let { " (${it.take(80)})" } ?: ""),
            )
            return result.fold(
                onSuccess = { HciResult.Ok(it) },
                onFailure = { HciResult.Failed(timing.lastError ?: "failed") },
            )
        }

        val reset = timed("HCI_Reset", UsbBtTiming.RESET_POLICY, OP_RESET)
        if (reset is HciResult.Failed) {
            val fwResult = firmwareLoader?.loadForDevice(device.vendorId, device.productId)
            if (fwResult is UsbBtFirmwareLoader.LoadResult.Uploaded) {
                step("firmware uploaded (${fwResult.detail}); re-running init")
                return initialize(localName, null)
            }
            val hint = when (fwResult) {
                is UsbBtFirmwareLoader.LoadResult.Failed -> fwResult.reason
                is UsbBtFirmwareLoader.LoadResult.NoFirmware -> "missing firmware asset: ${fwResult.assetName}"
                is UsbBtFirmwareLoader.LoadResult.NoFirmwareNeeded ->
                    "device is ROM-based (no upload required); check USB bus power or connection"
                is UsbBtFirmwareLoader.LoadResult.Skipped -> fwResult.detail
                else -> "no response to HCI_Reset"
            }
            return HciResult.Failed("HCI_Reset failed: ${reset.reason}; $hint")
        }

        val version = timed("Read_Local_Version", UsbBtTiming.READ_POLICY, OP_READ_LOCAL_VERSION)
        when (version) {
            is HciResult.Ok -> step("Local_Version ok (${version.value.size} return bytes)")
            is HciResult.Failed -> step("Local_Version failed (non-fatal): ${version.reason}")
        }
        when (val firmware = firmwareLoader?.loadForDevice(
            device.vendorId, device.productId, (version as? HciResult.Ok)?.value,
        )) {
            is UsbBtFirmwareLoader.LoadResult.Uploaded -> {
                step("firmware uploaded: ${firmware.detail}")
                val patchedReset = timed("Post_Firmware_Reset", UsbBtTiming.RESET_POLICY, OP_RESET)
                if (patchedReset is HciResult.Failed) return HciResult.Failed("post-firmware reset: ${patchedReset.reason}")
            }
            is UsbBtFirmwareLoader.LoadResult.Failed -> return HciResult.Failed("firmware setup failed: ${firmware.reason}")
            is UsbBtFirmwareLoader.LoadResult.NoFirmware -> step("no optional firmware asset: ${firmware.assetName}")
            is UsbBtFirmwareLoader.LoadResult.NoFirmwareNeeded -> step(firmware.detail)
            is UsbBtFirmwareLoader.LoadResult.Skipped -> step(firmware.detail)
            null -> Unit
        }

        when (val features = timed("Read_Local_Features", UsbBtTiming.READ_POLICY, OP_READ_LOCAL_FEATURES)) {
            is HciResult.Ok -> step("Local_Features ok (${features.value.size} return bytes)")
            is HciResult.Failed -> step("Local_Features failed (non-fatal): ${features.reason}")
        }

        val bdAddr = when (val addr = timed("Read_BD_ADDR", UsbBtTiming.READ_POLICY, OP_READ_BD_ADDR)) {
            is HciResult.Ok -> parseBdAddr(addr.value)?.also { step("BD_ADDR=$it") }
                ?: run { step("Read_BD_ADDR returned malformed address"); null }
            is HciResult.Failed -> {
                return HciResult.Failed("Read_BD_ADDR failed: ${addr.reason}")
            }
        }

        val bufferSize = when (val bs = timed("Read_Buffer_Size", UsbBtTiming.READ_POLICY, OP_READ_BUFFER_SIZE)) {
            is HciResult.Ok -> parseBufferSize(bs.value)?.also {
                step("Buffer_Size aclLen=${it.aclDataPacketLength} aclPkts=${it.totalNumAclPackets}")
            }
            is HciResult.Failed -> {
                step("Read_Buffer_Size failed (non-fatal): ${bs.reason}")
                null
            }
        }

        // 6. Set_Event_Mask
        timed(
            "Set_Event_Mask",
            UsbBtTiming.WRITE_POLICY,
            OP_SET_EVENT_MASK,
            encodeSetEventMask(),
        )

        // 7. Write_Local_Name (set name as early as possible so inquiry shows DiPlay-XXXX immediately)
        val suffix = bdAddr?.takeLast(5)?.replace(":", "") ?: "BT"
        val effectiveName = if (localName == "DiPlay") "DiPlay-$suffix" else localName
        val name = timed(
            "Write_Local_Name",
            UsbBtTiming.WRITE_POLICY,
            OP_WRITE_LOCAL_NAME,
            encodeLocalName(effectiveName),
        )
        if (name is HciResult.Failed) {
            step("Write_Local_Name failed (non-fatal): ${name.reason}")
        } else {
            step("Local_Name=$effectiveName ok")
        }

        // 8. Write_Simple_Pairing_Mode (enable SSP for seamless pairing with iPhone)
        val ssp = timed(
            "Write_Simple_Pairing_Mode",
            UsbBtTiming.WRITE_POLICY,
            OP_WRITE_SIMPLE_PAIRING_MODE,
            byteArrayOf(0x01),
        )
        if (ssp is HciResult.Failed) {
            step("Write_Simple_Pairing_Mode failed (non-fatal): ${ssp.reason}")
        }

        // 8b. Write_Authentication_Enable (0x00 = do not force legacy PIN code authentication under SSP)
        val authEnable = timed(
            "Write_Authentication_Enable",
            UsbBtTiming.WRITE_POLICY,
            OP_WRITE_AUTHENTICATION_ENABLE,
            byteArrayOf(0x00),
        )
        if (authEnable is HciResult.Failed) {
            step("Write_Authentication_Enable failed (non-fatal): ${authEnable.reason}")
        }

        // 9. Write_Inquiry_Mode (2 = Extended Inquiry Result or RSSI)
        timed(
            "Write_Inquiry_Mode",
            UsbBtTiming.WRITE_POLICY,
            OP_WRITE_INQUIRY_MODE,
            encodeWriteInquiryMode(2),
        )

        // 10. Write_Default_Link_Policy_Settings (0x0005 = role switch + sniff)
        timed(
            "Write_Default_Link_Policy",
            UsbBtTiming.WRITE_POLICY,
            OP_WRITE_DEFAULT_LINK_POLICY,
            encodeWriteDefaultLinkPolicy(5),
        )

        // 11. Write_Class_Of_Device (Handsfree car audio: 0x200408)
        val btIdentity = UsbBtIdentity(name = effectiveName)
        val cod = timed(
            "Write_Class_Of_Device",
            UsbBtTiming.WRITE_POLICY,
            OP_WRITE_CLASS_OF_DEVICE,
            encodeWriteClassOfDevice(btIdentity.classOfDevice),
        )
        if (cod is HciResult.Failed) {
            step("Write_Class_Of_Device failed (non-fatal): ${cod.reason}")
        }

        // 12. Read_Inquiry_Response_TX_Power_Level
        val txPower = when (val pwr = timed("Read_Inquiry_Response_TX_Power", UsbBtTiming.READ_POLICY, OP_READ_INQUIRY_RESPONSE_TX_POWER)) {
            is HciResult.Ok -> if (pwr.value.size >= 2 && pwr.value[0] == 0.toByte()) {
                pwr.value[1].toInt()
            } else null
            is HciResult.Failed -> null
        }

        // 13. Write_Extended_Inquiry_Response (crucial for iPhone to recognize CarPlay device)
        val eirBytes = btIdentity.extendedInquiryResponse(txPower)
        val eirResult = timed(
            "Write_Extended_Inquiry_Response",
            UsbBtTiming.WRITE_POLICY,
            OP_WRITE_EXTENDED_INQUIRY_RESPONSE,
            encodeWriteExtendedInquiryResponse(eirBytes),
        )
        if (eirResult is HciResult.Failed) {
            step("Write_Extended_Inquiry_Response failed (non-fatal): ${eirResult.reason}")
        } else {
            step("Extended_Inquiry_Response written (${eirBytes.size} bytes)")
        }

        // 14. Write_Inquiry_Scan_Type (interlaced, fallback to standard)
        val inqType = timed(
            "Write_Inquiry_Scan_Type",
            UsbBtTiming.WRITE_POLICY,
            OP_WRITE_INQUIRY_SCAN_TYPE,
            encodeWriteScanType(true),
        )
        if (inqType is HciResult.Failed) {
            timed(
                "Write_Inquiry_Scan_Type_Standard",
                UsbBtTiming.WRITE_POLICY,
                OP_WRITE_INQUIRY_SCAN_TYPE,
                encodeWriteScanType(false),
            )
        }

        // 14b. Write_Inquiry_Scan_Activity (640ms interval, 160ms window = 25% duty cycle for fast discovery)
        timed(
            "Write_Inquiry_Scan_Activity",
            UsbBtTiming.WRITE_POLICY,
            OP_WRITE_INQUIRY_SCAN_ACTIVITY,
            encodeWriteScanActivity(0x0400, 0x0100),
        )

        // 15. Write_Page_Scan_Type (interlaced, fallback to standard)
        val pageType = timed(
            "Write_Page_Scan_Type",
            UsbBtTiming.WRITE_POLICY,
            OP_WRITE_PAGE_SCAN_TYPE,
            encodeWriteScanType(true),
        )
        if (pageType is HciResult.Failed) {
            timed(
                "Write_Page_Scan_Type_Standard",
                UsbBtTiming.WRITE_POLICY,
                OP_WRITE_PAGE_SCAN_TYPE,
                encodeWriteScanType(false),
            )
        }

        // 15b. Write_Page_Scan_Activity (640ms interval, 80ms window)
        timed(
            "Write_Page_Scan_Activity",
            UsbBtTiming.WRITE_POLICY,
            OP_WRITE_PAGE_SCAN_ACTIVITY,
            encodeWriteScanActivity(0x0400, 0x0080),
        )

        // 16. Write_Scan_Enable (Inquiry + Page)
        val scan = timed(
            "Write_Scan_Enable",
            UsbBtTiming.WRITE_POLICY,
            OP_WRITE_SCAN_ENABLE,
            byteArrayOf(SCAN_INQUIRY_AND_PAGE.toByte()),
        )
        if (scan is HciResult.Failed) {
            return HciResult.Failed("Write_Scan_Enable failed: ${scan.reason}")
        }

        return HciResult.Ok(InitResult(bdAddr = bdAddr, bufferSize = bufferSize, steps = steps, advertisingName = effectiveName))
    }

    override fun close() {
        dispatcher.close()
        if (btInterface != null) {
            runCatching { connection.releaseInterface(btInterface) }
        }
        runCatching { connection.close() }
        Log.i(TAG, "HCI closed")
    }

    fun sendAcl(handle: Int, l2capPacket: ByteArray, timeoutMs: Int = 2_000): Boolean {
        val packet = runCatching { HciProtocol.encodeAcl(handle, l2capPacket) }.getOrElse {
            Log.w(TAG, "ACL encode failed: ${it.message}")
            return false
        }
        val sent = if (aclOutEndpoint != null) {
            connection.bulkTransfer(aclOutEndpoint, packet, packet.size, timeoutMs)
        } else {
            UsbNativeReset.bulkTransfer(connection, aclOutEpAddr, packet, 0, packet.size, timeoutMs)
        }
        if (sent != packet.size) {
            Log.w(TAG, "ACL bulkTransfer sent $sent/${packet.size}")
            return false
        }
        return true
    }

    fun pollAcl(timeoutMs: Int = 500): HciProtocol.AclPacket? {
        val buf = ByteArray(2048)
        val read = if (aclInEndpoint != null) {
            connection.bulkTransfer(aclInEndpoint, buf, buf.size, timeoutMs)
        } else {
            UsbNativeReset.bulkTransfer(connection, aclInEpAddr, buf, 0, buf.size, timeoutMs)
        }
        if (read <= 0) return null
        return HciProtocol.parseAcl(buf, read)
    }

    fun pollAclPackets(timeoutMs: Int = 100): List<HciProtocol.AclPacket> {
        val buf = ByteArray(2048)
        val read = if (aclInEndpoint != null) {
            connection.bulkTransfer(aclInEndpoint, buf, buf.size, timeoutMs)
        } else {
            UsbNativeReset.bulkTransfer(connection, aclInEpAddr, buf, 0, buf.size, timeoutMs)
        }
        if (read <= 0) return emptyList()
        return HciProtocol.parseAclPackets(buf, read)
    }

    fun pollEvent(timeoutMs: Int = 500): HciProtocol.HciEvent? = dispatcher.pollEvent(timeoutMs)
}