package com.adolfstreamx.app.player

data class EngineFallbackDecision(
    val shouldFallbackToLibVlc: Boolean,
    val useHardwareDecoderInLibVlc: Boolean,
    val reason: String?,
)

object EngineFallbackPolicy {

    fun decideOnMedia3Failure(
        classified: ClassifiedPlaybackError,
        decoderPreference: DecoderPreference,
        alreadyAttemptedLibVlcFallback: Boolean,
    ): EngineFallbackDecision {
        if (alreadyAttemptedLibVlcFallback || !classified.shouldFallbackToLibVlc || classified.isNetworkOrStream) {
            return EngineFallbackDecision(
                shouldFallbackToLibVlc = false,
                useHardwareDecoderInLibVlc = decoderPreference != DecoderPreference.SOFTWARE,
                reason = null,
            )
        }
        val useHw = when (decoderPreference) {
            DecoderPreference.SOFTWARE -> false
            DecoderPreference.HARDWARE -> true
            DecoderPreference.AUTO -> !classified.preferSoftwareInFallback
        }
        return EngineFallbackDecision(
            shouldFallbackToLibVlc = true,
            useHardwareDecoderInLibVlc = useHw,
            reason = "${classified.title}: ${classified.errorCodeName}",
        )
    }

    fun shouldRetryLibVlcWithSoftware(
        decoderPreference: DecoderPreference,
        wasUsingHardwareInLibVlc: Boolean,
        alreadyRetriedLibVlcSoftware: Boolean,
    ): Boolean {
        return decoderPreference == DecoderPreference.AUTO &&
            wasUsingHardwareInLibVlc &&
            !alreadyRetriedLibVlcSoftware
    }
}
