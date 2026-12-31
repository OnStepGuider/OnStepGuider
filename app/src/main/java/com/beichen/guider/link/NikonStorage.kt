package com.beichen.guider.link

import com.beichen.guider.link.PtpCameraLink as Ptp
import com.beichen.guider.link.PtpCameraLink.Response
import com.beichen.guider.link.PtpCameraLink.StorageTarget

/** 尼康及标准 PTP。双存即写卡一次，再由主机读回本张 JPEG。 */
internal object NikonStorage {
    fun modes(ops: Set<Int>, nikon: Boolean): Set<PhotoDestination> = buildSet {
        val recMedia = nikon && Ptp.OC_NIKON_CAPTURE_REC_MEDIA in ops
        val read = Ptp.OC_GET_OBJECT_INFO in ops && Ptp.OC_GET_OBJECT in ops
        if (read && (recMedia || (nikon && Ptp.OC_NIKON_CAPTURE in ops))) add(PhotoDestination.PHONE)
        if (recMedia || Ptp.OC_INITIATE_CAPTURE in ops || ops.isEmpty()) {
            add(PhotoDestination.CARD)
            if (read && Ptp.OC_GET_OBJECT_HANDLES in ops) add(PhotoDestination.BOTH)
        }
    }

    /**
     * 显式存储目标只允许等价的快门命令。0x9207 单参数不能指定介质，0x90C0 只能到 SDRAM。
     * 参考 libgphoto2 camlibs/ptp2/ptp.h 的 ptp_nikon_capture2 和 ptp_nikon_capture。
     */
    fun trigger(
        ops: Set<Int>,
        nikon: Boolean,
        target: StorageTarget,
        bulb: Boolean,
        prepareCard: () -> Boolean,
        send: (Int, IntArray) -> Response,
    ): Response {
        val destination = requireNotNull(target.expectedDestination)
        val unsupported = Response(Ptp.RC_OPERATION_NOT_SUPPORTED, intArrayOf(), null)
        if (destination !in modes(ops, nikon)) return unsupported
        var last = unsupported
        if (nikon && (ops.isEmpty() || Ptp.OC_NIKON_CAPTURE_REC_MEDIA in ops)) {
            last = send(Ptp.OC_NIKON_CAPTURE_REC_MEDIA, intArrayOf(-1, if (destination.card) 0 else 1))
            if (!last.unsupportedCommand()) return last
        }
        if (!destination.card) {
            // 老机型 0x90C0 没有可靠的 B 门结束路径，禁止切到默认介质碰运气。
            return if (!bulb && Ptp.OC_NIKON_CAPTURE in ops) {
                send(Ptp.OC_NIKON_CAPTURE, intArrayOf(-1))
            } else last
        }
        if (nikon && !prepareCard()) return Response(Ptp.RC_ACCESS_DENIED, intArrayOf(), null)
        if (bulb && (ops.isEmpty() || Ptp.OC_INITIATE_OPEN_CAPTURE in ops)) {
            last = send(Ptp.OC_INITIATE_OPEN_CAPTURE, intArrayOf(0, 0))
            if (!last.unsupportedCommand()) return last
        }
        return if (ops.isEmpty() || Ptp.OC_INITIATE_CAPTURE in ops) {
            send(Ptp.OC_INITIATE_CAPTURE, intArrayOf(0, 0))
        } else last
    }

    private fun Response.unsupportedCommand() = code == Ptp.RC_OPERATION_NOT_SUPPORTED ||
        code == Ptp.RC_PARAMETER_NOT_SUPPORTED || code == Ptp.RC_INVALID_PARAMETER

    /** DeleteObject(-1) 会删除全部对象，严禁把通配符当作内存句柄。 */
    fun memoryObject(handle: Int) = Ptp.isSdramHandle(handle) && (handle and 0xffff) in 1..0xfffe
}
