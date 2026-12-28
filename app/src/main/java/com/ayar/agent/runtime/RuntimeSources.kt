package com.ayar.agent.runtime

/**
 * Where the built-in Linux comes from (2.0). Everything here is pure data / string building so it is unit-tested.
 *
 *  - proot + loader + libtalloc + libandroid-shmem: Termux's official packages, shipped inside the APK as jniLibs
 *    (see scripts/fetch_runtime.sh), so nothing is downloaded for them.
 *  - Rootfs: Ubuntu Base 24.04.5 LTS (glibc, apt), official cdimage.ubuntu.com tarball, SHA-256 from its SHA256SUMS.
 *  - OpenCode: 4.1 = OpenCode 2, the glibc Linux build published on npm as `@opencode/cli-linux-<arch>` (tarball
 *    `package/bin/opencode`, same layout as 1.x), verified with the registry's SHA-512 `integrity`. GitHub release asset
 *    as a fallback. The unscoped `opencode-linux-<arch>` packages stay on 1.x, whose free models were switched off.
 */
enum class Abi(val androidName: String, val ubuntuArch: String, val opencodePackage: String, val githubAsset: String) {
    // linux-arm64 = glibc build; the -musl variant is only for Alpine.
    ARM64("arm64-v8a", "arm64", "@opencode/cli-linux-arm64", "opencode-linux-arm64.tar.gz"),
    // x64-baseline runs on CPUs without AVX2 (most x86_64 emulators / Chromebooks).
    X86_64("x86_64", "amd64", "@opencode/cli-linux-x64-baseline", "opencode-linux-x64-baseline.tar.gz");

    companion object {
        /** First supported ABI in the device's preference order (Build.SUPPORTED_ABIS); null = unsupported (32-bit only). */
        /** 4.8: Linux, OpenCode and the offline model need a 64-bit ABI; 32-bit-only phones get remote chat only. */
        fun has64Bit(supported: List<String>): Boolean = supported.any { s -> entries.any { it.androidName == s } }

        fun pick(supported: List<String>): Abi? {
            for (s in supported) entries.firstOrNull { it.androidName == s }?.let { return it }
            return null
        }

        /** nativeLibraryDir ends in lib/arm64 or lib/x86_64 once Android extracted our jniLibs. */
        fun fromNativeDirName(name: String): Abi? = when (name) {
            "arm64" -> ARM64
            "x86_64" -> X86_64
            else -> null
        }
    }
}

data class RootfsImage(val fileName: String, val sha256: String, val sizeBytes: Long, val release: String) {
    fun url(baseOverride: String?): String {
        val b = baseOverride?.trim()?.takeIf { it.isNotEmpty() }
        return when {
            b == null -> "$DEFAULT_BASE$fileName"
            b.endsWith(".tar.gz") -> b // the user pasted a full file URL
            else -> b.trimEnd('/') + "/" + fileName
        }
    }

    companion object {
        const val DEFAULT_BASE = "https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/"
    }
}

object RuntimeSources {
    const val UBUNTU_RELEASE = "24.04.5"

    fun rootfs(abi: Abi): RootfsImage = when (abi) {
        Abi.ARM64 -> RootfsImage(
            "ubuntu-base-24.04.5-base-arm64.tar.gz",
            "a91d5a93010193712d346d761372b7c9db6dfcf093893161c64ca107f05914f2", 29_936_675L, UBUNTU_RELEASE,
        )
        Abi.X86_64 -> RootfsImage(
            "ubuntu-base-24.04.5-base-amd64.tar.gz",
            "e77b6f10c2590cef872b33ee9f635a0e3fd1f57fb074c0e52b5c7f56147a0c86", 30_028_293L, UBUNTU_RELEASE,
        )
    }

    const val NPM_REGISTRY = "https://registry.npmjs.org"
    /** Public npm mirror that is often reachable when the main registry is slow (offered as a preset in Settings). */
    const val NPM_MIRROR_PRESET = "https://registry.npmmirror.com"
    const val GITHUB_RELEASES = "https://github.com/anomalyco/opencode/releases/download"

    /** Approximate sizes shown before the install (bytes). Download = what travels over the network. */
    const val OPENCODE_DOWNLOAD_APPROX = 127_000_000L // 2.6.7 arm64 tgz (measured 2026-12-26)
    const val OPENCODE_DISK_APPROX = 265_000_000L
    const val APT_DOWNLOAD_APPROX = 45_000_000L // package lists (~39 MB) + git/curl/ripgrep (~6 MB)
    const val INSTALLED_APPROX = 800_000_000L // measured: rootfs + basics + lists + OpenCode
    /** Free space required before starting (installed size + downloads kept during the install + margin). */
    const val REQUIRED_FREE = 1_200_000_000L

    fun totalDownload(abi: Abi): Long = rootfs(abi).sizeBytes + OPENCODE_DOWNLOAD_APPROX + APT_DOWNLOAD_APPROX

    /** `<registry>/<pkg>/latest` (or a pinned version); a scoped name goes as `@scope%2fname`. */
    fun npmMetadataUrl(registry: String?, abi: Abi, version: String = "latest"): String =
        normalizeRegistry(registry) + "/" + encodePackage(abi.opencodePackage) + "/" + version

    fun encodePackage(name: String): String = name.replace("/", "%2f")

    fun normalizeRegistry(registry: String?): String =
        registry?.trim()?.trimEnd('/')?.takeIf { it.startsWith("http://") || it.startsWith("https://") } ?: NPM_REGISTRY

    /**
     * GitHub fallback. Never `releases/latest/download/...`: on anomalyco/opencode "latest" can point at an unrelated
     * release (verified: it redirected to process-daemon-v0.6.1 and 404'd), so we always pin the version.
     */
    fun githubUrl(abi: Abi, version: String): String = "$GITHUB_RELEASES/v${version.removePrefix("v")}/${abi.githubAsset}"

    /** Default apt mirror for the Ubuntu architecture (ports for arm64). 3.5.2: https (http fallback in [GuestSetup.APT_UPDATE]). */
    fun defaultAptMirror(abi: Abi): String = when (abi) {
        Abi.ARM64 -> "https://ports.ubuntu.com/ubuntu-ports/"
        Abi.X86_64 -> "https://archive.ubuntu.com/ubuntu/"
    }

    fun securityMirror(abi: Abi): String = when (abi) {
        Abi.ARM64 -> "https://ports.ubuntu.com/ubuntu-ports/"
        Abi.X86_64 -> "https://security.ubuntu.com/ubuntu/"
    }

    /** Packages preinstalled in the rootfs; the agent installs everything else itself with apt/pip/npm. */
    val BASE_PACKAGES = listOf("ca-certificates", "git", "curl", "ripgrep", "bash")
}

/** Parsed npm package metadata (`dist.tarball`, `dist.integrity`). */
data class NpmDist(val version: String, val tarball: String, val integrity: String?, val unpackedSize: Long?)

object NpmMeta {
    fun parse(json: String): NpmDist? {
        return try {
            val o = org.json.JSONObject(json)
            val dist = o.optJSONObject("dist") ?: return null
            val v = o.optString("version").takeIf { it.isNotBlank() } ?: return null
            val t = dist.optString("tarball").takeIf { it.isNotBlank() } ?: return null
            NpmDist(v, t, dist.optString("integrity").takeIf { it.isNotBlank() }, dist.optLong("unpackedSize").takeIf { it > 0 })
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Mirrors keep npm's tarball path; rewrite the host so the file also comes from the mirror the user chose.
     * 4.1: scoped packages (`@opencode/cli-linux-arm64/-/cli-linux-arm64-2.6.7.tgz`) keep their scope.
     */
    fun tarballVia(registry: String?, dist: NpmDist): String {
        val reg = RuntimeSources.normalizeRegistry(registry)
        if (reg == RuntimeSources.NPM_REGISTRY) return dist.tarball
        val i = dist.tarball.indexOf("/-/")
        if (i < 0) return dist.tarball
        var pkgStart = dist.tarball.lastIndexOf('/', i - 1)
        val scope = dist.tarball.lastIndexOf('/', pkgStart - 1)
        if (scope >= 0 && dist.tarball.startsWith("/@", scope)) pkgStart = scope
        return reg + dist.tarball.substring(pkgStart)
    }

    /** Compares dotted versions numerically ("1.19.10" > "1.19.6"). */
    fun newer(candidate: String, installed: String?): Boolean {
        if (installed.isNullOrBlank()) return true
        val a = candidate.removePrefix("v").split('.', '-').map { it.toIntOrNull() ?: 0 }
        val b = installed.removePrefix("v").split('.', '-').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }
}
