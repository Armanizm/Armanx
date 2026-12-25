package com.ayar.agent.runtime

/** The install's steps, in order. Each one leaves a marker so a cancelled/failed install resumes where it stopped. */
enum class InstallStep(val marker: String) {
    CHECK("check"),
    DOWNLOAD_ROOTFS("rootfs-download"),
    EXTRACT_ROOTFS("rootfs-extract"),
    CONFIGURE("configure"),
    APT_BASICS("apt-basics"),
    DOWNLOAD_OPENCODE("opencode-download"),
    INSTALL_OPENCODE("opencode-install"),
    VERIFY("verify");

    companion object {
        /** Steps still to do given the markers found. CHECK and VERIFY always run; a missing step re-runs everything after it. */
        fun remaining(done: Set<String>): List<InstallStep> {
            val firstMissing = entries.filter { it != CHECK && it != VERIFY }.firstOrNull { it.marker !in done }
            val from = firstMissing?.ordinal ?: VERIFY.ordinal
            return listOf(CHECK) + entries.filter { it.ordinal >= from && it != CHECK }
        }
    }
}

enum class InstallErrorKind { UNSUPPORTED_ABI, NO_SPACE, NETWORK, HTTP, CHECKSUM, COMMAND, STORAGE, CANCELLED }

class InstallException(val kind: InstallErrorKind, val detail: String?, val logTail: List<String> = emptyList()) :
    Exception(detail ?: kind.name)

data class InstallProgress(
    val step: InstallStep,
    val index: Int,
    val count: Int,
    /** 0..1 inside the step, null = indeterminate. */
    val fraction: Float?,
    val bytes: Long = 0,
    val total: Long? = null,
    val line: String? = null,
)

object InstallErrors {
    fun fromDownload(e: DownloadException): InstallException = InstallException(
        when (e.reason) {
            DownloadError.NETWORK -> InstallErrorKind.NETWORK
            DownloadError.HTTP -> InstallErrorKind.HTTP
            DownloadError.CHECKSUM, DownloadError.SIZE -> InstallErrorKind.CHECKSUM
            DownloadError.STORAGE -> InstallErrorKind.STORAGE
            DownloadError.CANCELLED -> InstallErrorKind.CANCELLED
        },
        e.message,
    )

    /** apt/git failures caused by the network look like this; the UI then suggests a mirror / VPN. */
    fun looksLikeNetwork(lines: List<String>): Boolean {
        val t = lines.joinToString("\n").lowercase()
        return listOf("temporary failure resolving", "could not resolve", "connection timed out", "failed to fetch",
            "network is unreachable", "connection refused", "unable to connect").any { it in t }
    }

    fun looksLikeNoSpace(lines: List<String>): Boolean {
        val t = lines.joinToString("\n").lowercase()
        return "no space left" in t || "enospc" in t
    }
}

/** Free space each remaining step needs (bytes), for the check before starting. Measured on the sandbox install. */
object SpaceBudget {
    private fun cost(step: InstallStep): Long = when (step) {
        InstallStep.CHECK, InstallStep.VERIFY, InstallStep.CONFIGURE -> 0L
        InstallStep.DOWNLOAD_ROOTFS -> 31_000_000L
        InstallStep.EXTRACT_ROOTFS -> 90_000_000L
        InstallStep.APT_BASICS -> 260_000_000L
        InstallStep.DOWNLOAD_OPENCODE -> 80_000_000L
        InstallStep.INSTALL_OPENCODE -> 215_000_000L
    }

    const val MARGIN = 200_000_000L

    fun required(remaining: List<InstallStep>): Long = remaining.sumOf { cost(it) } + MARGIN
}
