package com.beichen.guider.link

/** 主相机拍摄的留存位置。与极轴解算临时取图、USB 传输方式分开。 */
internal enum class PhotoDestination(val phone: Boolean, val card: Boolean) {
    PHONE(true, false),
    CARD(false, true),
    BOTH(true, true),
}

/** 拍摄时需要遵守的具体要求。PHONE 仍用于解算临时取图和不报告机身存储方式的旧设备。 */
internal val PtpCameraLink.StorageTarget.expectedDestination: PhotoDestination?
    get() = when (this) {
        PtpCameraLink.StorageTarget.CAMERA_SD -> PhotoDestination.CARD
        PtpCameraLink.StorageTarget.BOTH -> PhotoDestination.BOTH
        PtpCameraLink.StorageTarget.PHONE_ONLY -> PhotoDestination.PHONE
        PtpCameraLink.StorageTarget.PHONE -> null
    }

/** current 来自机身读回或本次拍摄策略。机身即使不可写，也可能报告当前档位。 */
internal data class PhotoStorage(
    val driver: Driver,
    val current: PhotoDestination?,
    val writable: Set<PhotoDestination>,
) {
    enum class Driver { OFFLINE, FRELIT, FUJI, SONY, CANON, NIKON, PTP }

    val bodySetting get() = driver == Driver.FUJI || driver == Driver.SONY
    val target get() = when (current) {
        PhotoDestination.CARD -> PtpCameraLink.StorageTarget.CAMERA_SD
        PhotoDestination.BOTH -> PtpCameraLink.StorageTarget.BOTH
        PhotoDestination.PHONE -> PtpCameraLink.StorageTarget.PHONE_ONLY
        null -> PtpCameraLink.StorageTarget.PHONE
    }
    val phone get() = current?.phone ?: bodySetting

    companion object {
        val offline = PhotoStorage(Driver.OFFLINE, null, emptySet())
        val frelit = PhotoStorage(Driver.FRELIT, PhotoDestination.PHONE, emptySet())

        /** 旧版“下载到手机”不代表用户同意关闭写卡。优先保留卡，再考虑回传。 */
        fun local(driver: Driver, modes: Set<PhotoDestination>, saved: String?, legacyDownload: Boolean): PhotoStorage {
            require(driver == Driver.NIKON || driver == Driver.PTP || driver == Driver.CANON)
            val selected = modes.firstOrNull { it.name == saved }
                ?: PhotoDestination.BOTH.takeIf { legacyDownload && it in modes }
                ?: PhotoDestination.CARD.takeIf { it in modes }
                ?: modes.firstOrNull { it.card }
                ?: modes.singleOrNull()
            return PhotoStorage(driver, selected, modes)
        }
    }
}
