package com.daoyingtv.tv.playback

import androidx.media3.common.PlaybackException

internal enum class PlaybackFailure(val description: String, val preferLine: Boolean = false, val resetLivePosition: Boolean = false) {
    Network("网络连接失败"),
    Io("读取线路数据失败"),
    Timeout("连接或播放超时"),
    Http("线路返回异常 HTTP 响应"),
    Permission("线路访问受限"),
    Container("当前线路视频格式无效或不受支持", true),
    Manifest("当前线路播放清单无效或不受支持", true),
    Codec("设备不支持当前音视频编码", true),
    Decoder("设备解码器初始化失败", true),
    Interrupted("解码过程异常中断"),
    Audio("音频输出失败"),
    Drm("内容保护或授权验证失败"),
    LiveWindow("直播播放位置已过期", resetLivePosition = true),
    Unknown("播放失败");

    fun message(hasAlternatives: Boolean): String {
        val action = when {
            preferLine && hasAlternatives -> "请尝试切换线路"
            hasAlternatives -> "请重试或切换线路"
            preferLine -> "请返回详情"
            else -> "请重试或返回详情"
        }
        return "$description，$action"
    }
}

internal fun classifyPlaybackFailure(code: Int): PlaybackFailure = when (code) {
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED -> PlaybackFailure.Network

    PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
    PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE -> PlaybackFailure.Io

    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
    PlaybackException.ERROR_CODE_TIMEOUT -> PlaybackFailure.Timeout

    PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
    PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> PlaybackFailure.Http

    PlaybackException.ERROR_CODE_IO_NO_PERMISSION,
    PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED -> PlaybackFailure.Permission

    PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED -> PlaybackFailure.Container

    PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
    PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED -> PlaybackFailure.Manifest

    PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED -> PlaybackFailure.Codec

    PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
    PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED -> PlaybackFailure.Decoder

    PlaybackException.ERROR_CODE_DECODING_FAILED,
    PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED -> PlaybackFailure.Interrupted

    PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
    PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED,
    PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_WRITE_FAILED,
    PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_INIT_FAILED -> PlaybackFailure.Audio

    PlaybackException.ERROR_CODE_DRM_UNSPECIFIED,
    PlaybackException.ERROR_CODE_DRM_SCHEME_UNSUPPORTED,
    PlaybackException.ERROR_CODE_DRM_PROVISIONING_FAILED,
    PlaybackException.ERROR_CODE_DRM_CONTENT_ERROR,
    PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED,
    PlaybackException.ERROR_CODE_DRM_DISALLOWED_OPERATION,
    PlaybackException.ERROR_CODE_DRM_SYSTEM_ERROR,
    PlaybackException.ERROR_CODE_DRM_DEVICE_REVOKED,
    PlaybackException.ERROR_CODE_DRM_LICENSE_EXPIRED -> PlaybackFailure.Drm

    PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW -> PlaybackFailure.LiveWindow
    else -> PlaybackFailure.Unknown
}
