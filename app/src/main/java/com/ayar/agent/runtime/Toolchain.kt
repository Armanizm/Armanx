package com.ayar.agent.runtime

import java.math.BigInteger
import java.security.MessageDigest

/**
 * 2.1 «نصب ابزار ساخت APK»: an Android build toolchain inside the built-in Ubuntu, so the agent can build APKs on the
 * phone. Everything here is pure data and text (sources, checksums, scripts, config files), so it is unit-tested;
 * [ToolchainInstaller] only downloads, runs and reports.
 *
 * Why these pieces:
 *  - JDK: Ubuntu's `openjdk-17-jdk-headless` (arm64, from the apt mirror the user already chose).
 *  - Google's SDK zips (cmdline-tools, platforms, build-tools) are downloaded directly with a pinned SHA-256 instead
 *    of through `sdkmanager`: resumable, mirror-able, and checksum-verified. sdkmanager is still installed (licenses,
 *    extra platforms) and the zips land in the exact layout it uses.
 *  - Google ships aapt/aapt2/zipalign/aidl/... only as x86_64 Linux binaries. They are replaced by the static aarch64
 *    builds from github.com/lzhiyong/android-sdk-tools (static ⇒ no bionic/glibc dependency, unlike Termux's .debs,
 *    which are linked against Android's bionic and do not run in a glibc Ubuntu). d8 and apksigner are Java (jar) and
 *    run as-is. x86_64-only leftovers (lld, llvm-rs-cc, bcc_compat, lib64) are deleted.
 *  - Gradle 8.11.1 is unpacked once into the wrapper cache for the official URL, so `./gradlew` with that URL never
 *    downloads it again, and `gradle` is on PATH to create wrappers.
 */
data class ToolchainFile(
    val id: String,
    val fileName: String,
    val sha256: String,
    val sizeBytes: Long,
    /** Size once unpacked (approx, for the space check / display). */
    val unpackedBytes: Long,
    val source: Source,
    /** Path under the official base (Google: file name; GitHub: tag/asset; Gradle: file name). */
    val path: String = fileName,
) {
    enum class Source { GOOGLE, GITHUB, GRADLE }

    fun url(mirrors: ToolchainMirrors): String = when (source) {
        Source.GOOGLE -> Toolchain.base(mirrors.sdk, Toolchain.GOOGLE_BASE) + path
        Source.GRADLE -> Toolchain.base(mirrors.gradle, Toolchain.GRADLE_BASE) + path
        // GitHub mirrors are prefix proxies ("https://ghfast.top/") or a full replacement base ending in "/download/"
        Source.GITHUB -> {
            val m = mirrors.github?.trim()?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
            val official = Toolchain.GITHUB_BASE + path
            when {
                m == null -> official
                m.contains("/releases/download") -> m.trimEnd('/') + "/" + path
                else -> m.trimEnd('/') + "/" + official
            }
        }
    }
}

data class ToolchainMirrors(
    val sdk: String? = null,
    val gradle: String? = null,
    val github: String? = null,
)

/** Maven mirrors written into a Gradle init script (Google Maven / Maven Central / Gradle plugin portal). */
data class MavenMirror(val key: String, val google: String, val central: String, val plugins: String) {
    companion object {
        val ALIYUN = MavenMirror(
            "aliyun",
            "https://maven.aliyun.com/repository/google",
            "https://maven.aliyun.com/repository/central",
            "https://maven.aliyun.com/repository/gradle-plugin",
        )

        /** Stored setting → mirror: "" = none, "aliyun" = preset, any http(s) URL = one repo (e.g. a Nexus group) for all three. */
        fun parse(setting: String?): MavenMirror? {
            val s = setting?.trim().orEmpty()
            return when {
                s.isEmpty() -> null
                s.equals(ALIYUN.key, true) -> ALIYUN
                s.startsWith("https://") || s.startsWith("http://") -> s.trimEnd('/').let { MavenMirror("custom", it, it, it) }
                else -> null
            }
        }
    }
}

enum class ToolchainStep(val marker: String) {
    CHECK("tc-check"),
    APT_JDK("tc-apt-jdk"),
    DOWNLOAD("tc-download"),
    INSTALL_SDK("tc-install-sdk"),
    CONFIGURE("tc-configure"),
    VERIFY("tc-verify");

    companion object {
        /** Like [InstallStep.remaining]: CHECK and VERIFY always run; the first missing marker re-runs everything after it. */
        fun remaining(done: Set<String>): List<ToolchainStep> {
            val firstMissing = entries.filter { it != CHECK && it != VERIFY }.firstOrNull { it.marker !in done }
            val from = firstMissing?.ordinal ?: VERIFY.ordinal
            return listOf(CHECK) + entries.filter { it.ordinal >= from && it != CHECK }
        }
    }
}

/** One installed piece: the download it needs and the guest file whose presence means "installed". */
data class ToolchainComponent(val id: String, val file: ToolchainFile, val installedCheck: String)

object Toolchain {
    const val SDK = "/root/android-sdk"
    const val BUILD_TOOLS_VERSION = "35.0.0"
    const val BUILD_TOOLS = "$SDK/build-tools/$BUILD_TOOLS_VERSION"
    const val AAPT2 = "$BUILD_TOOLS/aapt2"
    const val JAVA_HOME = "/usr/lib/jvm/java-17-openjdk-arm64"
    const val GRADLE_VERSION = "8.11.1"
    const val GRADLE_LINK = "/opt/gradle"
    const val DL_DIR = "/var/cache/armanx-toolchain"
    const val READY_MARKER = "$SDK/.armanx-toolchain"
    const val ARM64_MARKER = "$BUILD_TOOLS/.armanx-arm64"
    const val PROFILE_D = "/etc/profile.d/armanx-android.sh"
    const val GRADLE_PROPS = "/root/.gradle/gradle.properties"
    const val GRADLE_INIT = "/root/.gradle/init.d/armanx-mirrors.gradle"
    const val PROJECT_AGENTS = "/root/projects/AGENTS.md"
    /**
     * 2.6.1: up to 2.6 the Android section was also copied to [PROJECT_AGENTS]. OpenCode reads that file *and* the global
     * AGENTS.md (which already has the section) whenever the chat folder is /root/projects itself or a project without
     * git (worktree "/"), so ~870 tokens went twice into every prompt. The copy is no longer written; ours is removed.
     */
    const val PROJECT_AGENTS_HEAD = "# Android builds in this Linux"
    fun isOurProjectAgents(text: String?): Boolean = text != null && text.startsWith(PROJECT_AGENTS_HEAD + "\n")
    const val SHARED_APK_DIR = SharedLayout.GUEST_APKS // 2.3.1: phone's Download/Armanx/APKs
    const val LOCAL_APK_DIR = "/root/projects/apk-out"

    const val GOOGLE_BASE = "https://dl.google.com/android/repository/"
    const val GRADLE_BASE = "https://services.gradle.org/distributions/"
    const val GITHUB_BASE = "https://github.com/"
    /** Public mirrors offered as presets (all files stay SHA-256-verified, so a mirror cannot swap them). */
    const val SDK_MIRROR_PRESET = "https://mirrors.cloud.tencent.com/AndroidSDK/"
    const val GRADLE_MIRROR_PRESET = "https://mirrors.cloud.tencent.com/gradle/"
    const val GITHUB_MIRROR_PRESET = "https://ghfast.top/"

    /** Real files (not alternatives symlinks) that mean the apt step is done. */
    val APT_CHECKS = listOf("$JAVA_HOME/bin/javac") // unzip/zip may be link2symlink links; they come in the same apt call
    val APT_PACKAGES = listOf("openjdk-17-jdk-headless", "unzip", "zip")
    const val APT_DOWNLOAD_APPROX = 122_000_000L // measured: "Need to get 122 MB"
    const val APT_DISK_APPROX = 284_000_000L

    // cmdline-tools 19.0 on purpose: from 24.0 on, `sdkmanager` is a wrapper around an x86_64-only `android` binary
    // (verified in the sandbox: "android: not found" on arm64); 19.0's sdkmanager is plain Java.
    // SHA-256 computed from the files; Google's SHA-1 from repository2-3.xml matched for every Google file.
    val CMDLINE_TOOLS = ToolchainFile("cmdline-tools", "commandlinetools-linux-13114758_latest.zip",
        "7ec965280a073311c339e571cd5de778b9975026cfcbe79f2b1cdcb1e15317ee", 164_760_899L, 164_738_989L, ToolchainFile.Source.GOOGLE)
    val PLATFORM_35 = ToolchainFile("platform-35", "platform-35_r02.zip",
        "0988cacad01b38a18a47bac14a0695f246bc76c1b06c0eeb8eb0dc825ab0c8e0", 64_273_788L, 102_589_879L, ToolchainFile.Source.GOOGLE)
    val PLATFORM_36 = ToolchainFile("platform-36", "platform-36_r02.zip",
        "37607369a28c5b640b3a7998868d45898ebcb777565a0e85f9acf36f29631d2e", 65_878_410L, 105_000_000L, ToolchainFile.Source.GOOGLE)
    val BUILD_TOOLS_ZIP = ToolchainFile("build-tools", "build-tools_r35_linux.zip",
        "bd3a4966912eb8b30ed0d00b0cda6b6543b949d5ffe00bea54c04c81e1561d88", 61_958_799L, 40_000_000L, ToolchainFile.Source.GOOGLE)
    /** lzhiyong/android-sdk-tools 36.0.0, static aarch64 (GitHub's own asset digest is the same SHA-256). */
    val ARM64_TOOLS = ToolchainFile("arm64-tools", "android-sdk-tools-static-aarch64-36.0.0.zip",
        "cbe5446eedfe788d7fe01af3681f18d1544dce1bf5064e4847e150a95c8f44e4", 13_551_377L, 30_120_016L, ToolchainFile.Source.GITHUB,
        path = "lzhiyong/android-sdk-tools/releases/download/36.0.0/android-sdk-tools-static-aarch64.zip")
    val GRADLE = ToolchainFile("gradle", "gradle-8.11.1-bin.zip",
        "f397b287023acdba1e9f6fc5ea72d22dd63669d59ed4a289a29b1a76eee151c6", 136_920_070L, 151_472_599L, ToolchainFile.Source.GRADLE)

    val COMPONENTS = listOf(
        ToolchainComponent("cmdline-tools", CMDLINE_TOOLS, "$SDK/cmdline-tools/latest/bin/sdkmanager"),
        ToolchainComponent("platform-35", PLATFORM_35, "$SDK/platforms/android-35/android.jar"),
        ToolchainComponent("platform-36", PLATFORM_36, "$SDK/platforms/android-36/android.jar"),
        ToolchainComponent("build-tools", BUILD_TOOLS_ZIP, "$BUILD_TOOLS/lib/d8.jar"),
        ToolchainComponent("arm64-tools", ARM64_TOOLS, ARM64_MARKER),
        // checked through the real path: /opt/gradle is a guest-absolute symlink the host cannot follow
        ToolchainComponent("gradle", GRADLE, "$GRADLE_WRAPPER_DIR/gradle-$GRADLE_VERSION/bin/gradle"),
    )

    /** Native tools taken from the arm64 zip into build-tools (everything Google ships there as x86_64). */
    val ARM64_BUILD_TOOLS = listOf("aapt", "aapt2", "aidl", "dexdump", "split-select", "zipalign")
    val ARM64_PLATFORM_TOOLS = listOf("adb", "fastboot", "etc1tool", "hprof-conv", "sqlite3")
    /** x86_64-only files in Google's build-tools with no arm64 replacement (would only fail with "Exec format error"). */
    val X86_ONLY = listOf("lld", "lld-bin", "llvm-rs-cc", "bcc_compat", "lib64", "aarch64-linux-android-ld",
        "arm-linux-androideabi-ld", "i686-linux-android-ld", "mipsel-linux-android-ld", "x86_64-linux-android-ld")

    /** Android SDK license hashes (the same files `sdkmanager --licenses` writes after "y"). */
    const val LICENSE_SDK = "\n24333f8a63b6825ea9c5514f83c2829b004d1fee\n"
    const val LICENSE_PREVIEW = "\n84831b9409646a918e30573bab4c9c91346d8abd\n"

    fun base(override: String?, official: String): String {
        val o = override?.trim()?.takeIf { it.startsWith("http://") || it.startsWith("https://") } ?: return official
        return o.trimEnd('/') + "/"
    }

    val totalDownload: Long get() = APT_DOWNLOAD_APPROX + COMPONENTS.sumOf { it.file.sizeBytes }
    /** Measured on the sandbox: JDK 284 MB + SDK ~560 MB + Gradle 150 MB (before the first project's ~0.4–1 GB of caches). */
    const val INSTALLED_APPROX = 1_000_000_000L
    /** Room for the first build's Gradle caches and dependencies. */
    const val FIRST_BUILD_APPROX = 700_000_000L
    const val MARGIN = 300_000_000L

    /** Free space the remaining work needs: downloads kept until unpacked + unpacked size + margin. */
    fun requiredSpace(missing: List<ToolchainComponent>, needApt: Boolean): Long =
        (if (needApt) APT_DOWNLOAD_APPROX + APT_DISK_APPROX else 0L) +
            missing.sumOf { it.file.sizeBytes + it.file.unpackedBytes } + MARGIN

    fun guestFile(f: ToolchainFile) = "$DL_DIR/${f.fileName}"

    /** Wrapper cache dir name: base-36 MD5 of the distribution URL (Gradle's PathAssembler). */
    fun wrapperHash(distributionUrl: String): String =
        BigInteger(1, MessageDigest.getInstance("MD5").digest(distributionUrl.toByteArray(Charsets.UTF_8))).toString(36)

    const val GRADLE_DIST_URL = "${GRADLE_BASE}gradle-$GRADLE_VERSION-bin.zip"
    val GRADLE_WRAPPER_DIR: String get() = "/root/.gradle/wrapper/dists/gradle-$GRADLE_VERSION-bin/${wrapperHash(GRADLE_DIST_URL)}"

    fun aptCommand(): String =
        "set -e; export DEBIAN_FRONTEND=noninteractive; ${GuestSetup.aptUpdate()}; apt-get install -y --no-install-recommends ${APT_PACKAGES.joinToString(" ")}; apt-get clean"

    /**
     * Unpacks the downloaded zips into the SDK layout (idempotent: each piece is skipped when already in place) and
     * deletes each zip once unpacked. Runs with bash inside the guest; `set -e` so the first failure stops it.
     */
    fun installScript(): String = buildString {
        appendLine("set -e")
        appendLine("SDK=$SDK; DL=$DL_DIR; BT=$BUILD_TOOLS")
        appendLine("mkdir -p \$SDK/licenses \$SDK/platforms \$SDK/build-tools \$SDK/cmdline-tools \$SDK/platform-tools")
        appendLine("printf '$LICENSE_SDK' > \$SDK/licenses/android-sdk-license".replace("\n", "\\n"))
        appendLine("printf '$LICENSE_PREVIEW' > \$SDK/licenses/android-sdk-preview-license".replace("\n", "\\n"))
        appendLine("unz() { rm -rf \"\$2\"; mkdir -p \"\$2\"; unzip -q -o \"\$1\" -d \"\$2\"; }")
        // cmdline-tools → cmdline-tools/latest
        appendLine("if [ ! -x \$SDK/cmdline-tools/latest/bin/sdkmanager ]; then echo '» cmdline-tools'")
        appendLine("  unz \$DL/${CMDLINE_TOOLS.fileName} \$SDK/cmdline-tools/.unz")
        appendLine("  rm -rf \$SDK/cmdline-tools/latest; mv \$SDK/cmdline-tools/.unz/cmdline-tools \$SDK/cmdline-tools/latest; rm -rf \$SDK/cmdline-tools/.unz; fi")
        appendLine("rm -f \$DL/${CMDLINE_TOOLS.fileName}")
        for ((p, f) in listOf(35 to PLATFORM_35, 36 to PLATFORM_36)) {
            appendLine("if [ ! -f \$SDK/platforms/android-$p/android.jar ]; then echo '» platforms;android-$p'")
            appendLine("  unz \$DL/${f.fileName} \$SDK/platforms/.unz")
            appendLine("  rm -rf \$SDK/platforms/android-$p; mv \$SDK/platforms/.unz/android-$p \$SDK/platforms/android-$p; rm -rf \$SDK/platforms/.unz; fi")
            appendLine("rm -f \$DL/${f.fileName}")
        }
        // build-tools (zip's top folder is "android-15")
        appendLine("if [ ! -f \$BT/lib/d8.jar ]; then echo '» build-tools;$BUILD_TOOLS_VERSION'")
        appendLine("  unz \$DL/${BUILD_TOOLS_ZIP.fileName} \$SDK/build-tools/.unz")
        appendLine("  rm -rf \$BT; mv \$SDK/build-tools/.unz/android-15 \$BT; rm -rf \$SDK/build-tools/.unz; rm -f \$BT/.armanx-arm64; fi")
        appendLine("rm -f \$DL/${BUILD_TOOLS_ZIP.fileName}")
        // arm64 natives replace the x86_64 ones
        appendLine("if [ ! -f $ARM64_MARKER ] || [ -f \$DL/${ARM64_TOOLS.fileName} ]; then echo '» arm64 aapt2/aapt/zipalign/aidl'")
        appendLine("  unz \$DL/${ARM64_TOOLS.fileName} \$SDK/.arm64")
        appendLine("  for b in ${ARM64_BUILD_TOOLS.joinToString(" ")}; do cp -f \$SDK/.arm64/build-tools/\$b \$BT/\$b; chmod 755 \$BT/\$b; done")
        appendLine("  for b in ${ARM64_PLATFORM_TOOLS.joinToString(" ")}; do cp -f \$SDK/.arm64/platform-tools/\$b \$SDK/platform-tools/\$b; chmod 755 \$SDK/platform-tools/\$b; done")
        appendLine("  cd \$BT && rm -rf ${X86_ONLY.joinToString(" ")}; cd /root")
        appendLine("  printf 'Pkg.Desc = Android SDK Platform-Tools (arm64, lzhiyong/android-sdk-tools 36.0.0)\\nPkg.Revision = 36.0.0\\nPkg.Path = platform-tools\\n' > \$SDK/platform-tools/source.properties")
        appendLine("  rm -rf \$SDK/.arm64; echo '${ARM64_TOOLS.sha256}' > $ARM64_MARKER; fi")
        appendLine("rm -f \$DL/${ARM64_TOOLS.fileName}")
        // Gradle → wrapper cache (official URL) + /opt/gradle + /usr/local/bin/gradle
        appendLine("W=$GRADLE_WRAPPER_DIR")
        appendLine("if [ ! -x \$W/gradle-$GRADLE_VERSION/bin/gradle ]; then echo '» gradle $GRADLE_VERSION'")
        // unpack beside it and rename, so an interrupted unzip never looks finished
        appendLine("  rm -rf \$W \$W.unz; mkdir -p \$W.unz; unzip -q -o \$DL/${GRADLE.fileName} -d \$W.unz; mv \$W.unz \$W; fi")
        appendLine("touch \$W/gradle-$GRADLE_VERSION-bin.zip.ok \$W/gradle-$GRADLE_VERSION-bin.zip.lck")
        appendLine("ln -sfn \$W/gradle-$GRADLE_VERSION $GRADLE_LINK; ln -sfn $GRADLE_LINK/bin/gradle /usr/local/bin/gradle")
        appendLine("rm -f \$DL/${GRADLE.fileName}")
        appendLine("rmdir \$DL 2>/dev/null || true")
        appendLine("echo OK")
    }

    /** Guest environment for every Linux command once the toolchain is installed (the server, terminal, automations). */
    fun env(): Map<String, String> = mapOf(
        "JAVA_HOME" to JAVA_HOME,
        "ANDROID_HOME" to SDK,
        "ANDROID_SDK_ROOT" to SDK,
        "PATH" to pathWith(ProotCommand.GUEST_PATH),
    )

    fun pathWith(base: String): String =
        "$SDK/cmdline-tools/latest/bin:$SDK/platform-tools:$BUILD_TOOLS:$GRADLE_LINK/bin:$JAVA_HOME/bin:$base"

    val PROFILE_SCRIPT = """# Android build toolchain (written by Armanx)
export JAVA_HOME=$JAVA_HOME
export ANDROID_HOME=$SDK
export ANDROID_SDK_ROOT=$SDK
case ":${'$'}PATH:" in *":$SDK/cmdline-tools/latest/bin:"*) ;; *) export PATH="${pathWith("${'$'}PATH")}" ;; esac
"""

    const val PROPS_BEGIN = "# >>> Armanx (managed block: edited by the app's APK-toolchain installer)"
    const val PROPS_END = "# <<< Armanx"

    /**
     * The managed block of ~/.gradle/gradle.properties. Phone-friendly: 1.5 GB heap, serial GC, 2 workers, no file
     * watching (inotify is unreliable under proot), Kotlin compiled in-process (no second daemon), a daemon that dies
     * after 15 idle minutes. The aapt2 override is the essential line: AGP's own aapt2 from Maven is x86_64.
     */
    fun gradleProps(proxy: java.net.InetSocketAddress?, heapMb: Int = 1536): String = buildString {
        appendLine(PROPS_BEGIN)
        appendLine("android.aapt2FromMavenOverride=$AAPT2")
        appendLine("org.gradle.jvmargs=-Xmx${heapMb}m -XX:MaxMetaspaceSize=512m -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -Dfile.encoding=UTF-8")
        appendLine("org.gradle.daemon=true")
        appendLine("org.gradle.daemon.idletimeout=900000")
        appendLine("org.gradle.parallel=false")
        appendLine("org.gradle.workers.max=2")
        appendLine("org.gradle.caching=true")
        appendLine("org.gradle.vfs.watch=false")
        appendLine("org.gradle.configureondemand=false")
        appendLine("kotlin.compiler.execution.strategy=in-process")
        appendLine("kotlin.incremental=true")
        appendLine("android.useAndroidX=true")
        if (proxy != null) {
            val h = proxy.hostString; val p = proxy.port
            for (s in listOf("http", "https")) {
                appendLine("systemProp.$s.proxyHost=$h")
                appendLine("systemProp.$s.proxyPort=$p")
                appendLine("systemProp.$s.nonProxyHosts=localhost|127.0.0.1")
            }
        }
        appendLine(PROPS_END)
    }

    /** Replaces our block in an existing gradle.properties, keeping whatever the user/agent added outside it. */
    fun mergeProps(existing: String?, block: String): String {
        val old = existing.orEmpty()
        val s = old.indexOf(PROPS_BEGIN)
        val e = old.indexOf(PROPS_END)
        val outside = if (s >= 0 && e > s) old.substring(0, s) + old.substring(e + PROPS_END.length).trimStart('\n') else old
        val kept = outside.trimEnd()
        return (if (kept.isEmpty()) "" else kept + "\n\n") + block
    }

    /** Removes our block (uninstall). Returns null when nothing else is left in the file. */
    fun removeProps(existing: String?): String? {
        val r = mergeProps(existing, "").trimEnd()
        return r.ifEmpty { null }?.plus("\n")
    }

    /** Gradle init script that sends Google Maven / Maven Central / plugin portal requests to [m]. */
    fun mavenInitScript(m: MavenMirror): String = """// Armanx: Maven mirror for Iran (written by the app; remove the mirror in Settings to delete this file)
def armanxRewrite = { repo ->
    if (!(repo instanceof MavenArtifactRepository)) return
    def u = repo.url.toString()
    if (u.contains('dl.google.com') || u.contains('maven.google.com')) repo.url = '${m.google}'
    else if (u.contains('repo.maven.apache.org') || u.contains('repo1.maven.org')) repo.url = '${m.central}'
    else if (u.contains('plugins.gradle.org')) repo.url = '${m.plugins}'
}
beforeSettings { settings ->
    settings.pluginManagement.repositories.configureEach { armanxRewrite(it) }
    settings.dependencyResolutionManagement.repositories.configureEach { armanxRewrite(it) }
}
allprojects {
    buildscript.repositories.configureEach { armanxRewrite(it) }
    repositories.configureEach { armanxRewrite(it) }
}
"""

    /** Commands run by VERIFY; every line must succeed. Output lines are shown in the step's log. */
    fun verifyCommand(): String = listOf(
        "set -e",
        ". $PROFILE_D",
        "java -version 2>&1 | head -1",
        "$AAPT2 version",
        "$BUILD_TOOLS/zipalign 2>&1 | head -1 || true",
        "$BUILD_TOOLS/apksigner --version",
        "$BUILD_TOOLS/d8 --version 2>&1 | head -1",
        "test -f $SDK/platforms/android-35/android.jar",
        "sdkmanager --sdk_root=$SDK --version",
        "gradle --version --offline -q 2>/dev/null | grep -m1 '^Gradle' || gradle --version | grep -m1 '^Gradle'",
        "touch $READY_MARKER",
        "echo OK",
    ).joinToString("\n")

    /** Uninstall: SDK, Gradle (+ optionally its caches), our env files; optionally the JDK via apt. */
    fun uninstallCommand(removeJdk: Boolean, removeGradleCaches: Boolean): String = buildList {
        add("rm -rf $SDK $DL_DIR $PROFILE_D $GRADLE_INIT /usr/local/bin/gradle $GRADLE_LINK /root/.gradle/wrapper/dists/gradle-$GRADLE_VERSION-bin")
        if (removeGradleCaches) add("rm -rf /root/.gradle/caches /root/.gradle/daemon /root/.gradle/native /root/.android/cache")
        if (removeJdk) add("apt-get remove -y openjdk-17-jdk-headless openjdk-17-jre-headless && apt-get autoremove -y && apt-get clean")
        add("echo OK")
    }.joinToString("; ")

    /** Paths "free space" may delete once the toolchain exists (Gradle rebuilds them on demand). */
    val GRADLE_CACHE_PATHS = listOf("root/.gradle/caches/build-cache-1", "root/.gradle/daemon", "root/.gradle/.tmp")

    /** Agent instructions (appended to the global AGENTS.md and copied to /root/projects/AGENTS.md). */
    val AGENTS_SECTION = """
## Building Android APKs on this phone (toolchain installed by the Armanx app)

Installed: JDK 17 (`JAVA_HOME=$JAVA_HOME`), Android SDK at `$SDK` (`ANDROID_HOME`):
platforms `android-35` and `android-36`, build-tools `$BUILD_TOOLS_VERSION` whose native tools (aapt, aapt2, zipalign,
aidl, dexdump) are **arm64** builds (Google's are x86_64 and cannot run here); `d8` and `apksigner` run from their jars.
`sdkmanager` is in PATH. Gradle $GRADLE_VERSION is preinstalled (`gradle` in PATH) and pre-cached for the wrapper.

Rules that matter here:
- Use Gradle **$GRADLE_VERSION** with Android Gradle Plugin **8.7.3** and, for Kotlin, the Kotlin Android plugin
  **2.0.21** (this combination was tested on this setup; newer AGP 8.x may work but is untested). `compileSdk = 35` (or 36), `targetSdk = 35`, `minSdk = 24`, and always
  `buildToolsVersion = "$BUILD_TOOLS_VERSION"` (any other build-tools version would be downloaded as x86_64 and fail).
- Do NOT install build-tools, platform-tools, NDK, CMake or emulators with sdkmanager: they are x86_64-only binaries.
  Extra *platforms* are fine: `sdkmanager "platforms;android-34"`.
- `~/.gradle/gradle.properties` already sets `android.aapt2FromMavenOverride=$AAPT2` (required; AGP's own aapt2
  is x86_64), a 1.5 GB heap and phone-friendly settings. Do not override them in the project unless a build runs out of
  memory (then lower `-Xmx`, never raise it above 2048m).
- New project: write the files yourself (settings.gradle(.kts), build.gradle(.kts), app/src/main/...), add
  `local.properties` with `sdk.dir=$SDK`, then run `gradle wrapper --gradle-version $GRADLE_VERSION --distribution-type bin`
  (Gradle itself is cached; do not pass `--offline`, the plugins still have to resolve) and keep
  `distributionUrl=https\://services.gradle.org/distributions/gradle-$GRADLE_VERSION-bin.zip`.
- Build: `./gradlew assembleDebug --console=plain`. The first build downloads ~150–400 MB of dependencies from Google
  Maven and Maven Central and can take 5–15 minutes on a phone; later builds take about 1–3 minutes. Do not use
  `--parallel`. If Gradle dies ("Daemon disappeared", "Killed", OutOfMemory) run `./gradlew --stop` and retry.
- Debug builds are signed automatically with `~/.android/debug.keystore`. For a release build create your own keystore
  with `keytool` and never commit it or print its passwords.
- The APK ends up in `app/build/outputs/apk/debug/app-debug.apk`. After a successful build copy it to
  `$SHARED_APK_DIR/` when `${SharedLayout.GUEST_ROOT}` exists (that is the phone's `Download/Armanx/APKs` folder, visible
  in any file manager), otherwise to `$LOCAL_APK_DIR/`, with a descriptive name (`<app>-<version>-debug.apk`). Then tell the user the path and that the
  Armanx app shows it under «APKهای ساخته‌شده» with an «نصب» (install) button.
- No emulator or connected device here; you cannot run instrumented tests. Unit tests (`./gradlew testDebugUnitTest`) work.
- No Android Studio templates: prefer plain Views or Jetpack Compose with few dependencies (Compose builds are slower).
"""
}
