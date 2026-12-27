package com.daoyingtv.tv.playback

import androidx.media3.common.PlaybackException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackFailureTest {
    @Test fun distinguishesNetworkHttpAndTimeoutFromFormatFailures() {
        assertEquals(PlaybackFailure.Network, classifyPlaybackFailure(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
        assertEquals(PlaybackFailure.Timeout, classifyPlaybackFailure(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT))
        assertEquals(PlaybackFailure.Http, classifyPlaybackFailure(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS))
        assertEquals(PlaybackFailure.Container, classifyPlaybackFailure(PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED))
        assertEquals(PlaybackFailure.Manifest, classifyPlaybackFailure(PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED))
    }

    @Test fun distinguishesDecoderInitializationUnsupportedCodecAndInterruption() {
        assertEquals(PlaybackFailure.Decoder, classifyPlaybackFailure(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED))
        assertEquals(PlaybackFailure.Codec, classifyPlaybackFailure(PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES))
        assertEquals(PlaybackFailure.Interrupted, classifyPlaybackFailure(PlaybackException.ERROR_CODE_DECODING_FAILED))
        assertEquals(PlaybackFailure.Audio, classifyPlaybackFailure(PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED))
        assertEquals(PlaybackFailure.Unknown, classifyPlaybackFailure(PlaybackException.ERROR_CODE_UNSPECIFIED))
    }

    @Test fun errorActionsRespectAvailabilityAndLiveRetryPosition() {
        assertTrue(PlaybackFailure.Container.preferLine)
        assertTrue(PlaybackFailure.Container.message(true).contains("切换线路"))
        assertTrue(PlaybackFailure.Container.message(false).contains("返回详情"))
        assertFalse(PlaybackFailure.Timeout.preferLine)
        assertTrue(PlaybackFailure.Timeout.message(true).contains("重试"))
        assertTrue(classifyPlaybackFailure(PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW).resetLivePosition)
        assertFalse(PlaybackFailure.Network.resetLivePosition)
    }
}
