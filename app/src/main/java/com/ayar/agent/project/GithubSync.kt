package com.ayar.agent.project

/**
 * 5.23 «همگام‌سازی با گیت‌هاب»: pure rules for backing a project up to the user's own GitHub repository
 * (the idea of Anvex, MIT; own light implementation). The token never appears in a command, a remote URL
 * or a log: git reads it from the environment through a credential helper, and only the app's own
 * sync screen (after the user's clear confirmation) ever pushes. Nothing is force-pushed and a diverged
 * history is reported, never overwritten.
 */
object GithubSync {
    const val TOKEN_ENV = "NOVA_GH_TOKEN"

    private val NAME = Regex("[A-Za-z0-9][A-Za-z0-9_.-]{0,99}")

    /** "owner/repo" from what the user typed (a bare pair or a github.com URL), or null when it is not one. */
    fun parseRepo(input: String): String? {
        var s = input.trim().removeSuffix(".git").trimEnd('/')
        s = s.removePrefix("https://github.com/").removePrefix("http://github.com/")
            .removePrefix("git@github.com:").removePrefix("github.com/")
        val parts = s.split('/')
        if (parts.size != 2) return null
        val (owner, repo) = parts
        if (!NAME.matches(owner) || !NAME.matches(repo)) return null
        if (owner.contains("..") || repo.contains("..")) return null
        return "$owner/$repo"
    }

    /** The remote URL stored in the project: plain https, never with a token inside. */
    fun remoteUrl(repo: String): String = "https://github.com/$repo.git"

    private fun q(s: String) = "'" + s.replace("'", "'\\''") + "'"

    // The helper prints the token from the environment; the command text itself holds no secret.
    private const val CRED =
        "-c credential.helper='!f() { echo username=x-access-token; echo \"password=\$NOVA_GH_TOKEN\"; }; f'"

    private fun git(dir: String) = "git -c safe.directory='*' -c core.quotepath=off -C ${q(dir)}"

    /** Connect (or re-point) the project's origin at [repo]; creates the repo locally when it is not one yet. */
    fun connectCommand(dir: String, repo: String): String =
        "cd ${q(dir)} && (git rev-parse --is-inside-work-tree >/dev/null 2>&1 || git init -q) && " +
            "(${git(dir)} remote get-url origin >/dev/null 2>&1 && ${git(dir)} remote set-url origin ${q(remoteUrl(repo))} " +
            "|| ${git(dir)} remote add origin ${q(remoteUrl(repo))})"

    /** Current branch name (empty before the first commit on some gits; the caller falls back to main). */
    fun branchCommand(dir: String) = "${git(dir)} branch --show-current"

    fun statusCommand(dir: String) = "${git(dir)} status --porcelain=v1 -uall | head -50"

    /** Fetch the remote branch so ahead/behind can be told honestly; read-only on both sides. */
    fun fetchCommand(dir: String, branch: String) =
        "${git(dir)} $CRED fetch --quiet origin ${q(branch)}"

    /** "ahead behind" counts against the fetched remote branch; fails when the branch is new upstream. */
    fun countsCommand(dir: String, branch: String) =
        "${git(dir)} rev-list --left-right --count HEAD...origin/${q(branch)}"

    /**
     * The backup itself, run only after the user's confirmation: commit whatever changed (a clear
     * message), then push. No force, ever; a rejected push stays rejected and is reported.
     */
    fun pushCommand(dir: String, branch: String, message: String): String =
        "${git(dir)} add -A && " +
            "(${git(dir)} diff --cached --quiet || ${git(dir)} " +
            "-c user.name='Nova' -c user.email='nova@localhost' commit -q -m ${q(message)}) && " +
            "${git(dir)} $CRED push -u origin ${q(branch)}"

    /** 5.24: unmerged (conflicted) paths, one per line; empty output means no conflict. */
    fun conflictsCommand(dir: String) = "${git(dir)} diff --name-only --diff-filter=U | head -50"

    /** 5.24: true while a merge is in progress (MERGE_HEAD exists), i.e. a conflict waits for the user. */
    fun mergeStateCommand(dir: String) = "${git(dir)} rev-parse -q --verify MERGE_HEAD"

    /**
     * 5.24 pull, run only after the user's confirmation and a clean-tree check by the caller:
     * fast-forward when possible, otherwise a real merge commit. Never force, never rebase away
     * local work, and a conflict stops here for the user — nothing is auto-resolved or overwritten.
     */
    fun pullCommand(dir: String, branch: String): String =
        "${git(dir)} $CRED pull --no-rebase --no-edit origin ${q(branch)}"

    /** 5.24: give up an in-progress merge, restoring the exact pre-pull state (the user's escape hatch). */
    fun abortMergeCommand(dir: String) = "${git(dir)} merge --abort"

    /** Conflicted paths from [conflictsCommand] output, capped so the report stays readable. */
    fun parseConflicts(out: String): List<String> =
        out.lines().map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(50)

    /** Ahead/behind from [countsCommand] output ("3\t1"), or null when it cannot be read. */
    fun parseCounts(out: String): Pair<Int, Int>? {
        val p = out.trim().split(Regex("\\s+"))
        if (p.size != 2) return null
        val a = p[0].toIntOrNull() ?: return null
        val b = p[1].toIntOrNull() ?: return null
        return a to b
    }

    /** True when pushing would need a merge first: the remote has commits the project does not. */
    fun diverged(ahead: Int, behind: Int): Boolean = behind > 0

    /** A token-shaped string must never reach a log or the chat; used to scrub git output before showing it. */
    fun scrub(text: String, token: String): String =
        if (token.isBlank()) text else text.replace(token, "•••")
}
