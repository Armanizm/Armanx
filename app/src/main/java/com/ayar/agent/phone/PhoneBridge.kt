package com.ayar.agent.phone

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.ayar.agent.App
import com.ayar.agent.R
import com.ayar.agent.agent.Approval
import com.ayar.agent.agent.ApprovalLevel
import com.ayar.agent.agent.ToolCall
import com.ayar.agent.agent.ToolResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

/** 3.3: the pure HTTP part of the bridge for online models (unit-tested). */
object BridgeProtocol {
    const val HEADER = "x-armanx-token"
    const val MAX_BODY = 64 * 1024

    data class Req(val method: String, val path: String, val headers: Map<String, String>, val body: String)
    sealed class Route {
        object Tools : Route()
        data class Call(val tool: String, val args: JSONObject) : Route()
        data class Fail(val status: Int, val message: String) : Route()
    }

    fun parseHead(head: String, body: String): Req? {
        val lines = head.split("\r\n", "\n").filter { it.isNotEmpty() }
        val first = lines.firstOrNull()?.split(' ') ?: return null
        if (first.size < 2) return null
        val h = HashMap<String, String>()
        for (l in lines.drop(1)) { val i = l.indexOf(':'); if (i > 0) h[l.substring(0, i).trim().lowercase()] = l.substring(i + 1).trim() }
        return Req(first[0].uppercase(), first[1], h, body)
    }

    /** Token check (constant time), then GET /tools or POST /call/<tool> with a JSON object body. */
    fun route(r: Req, token: String, exposed: Set<String>): Route {
        val t = r.headers[HEADER].orEmpty()
        if (token.isEmpty() || !java.security.MessageDigest.isEqual(t.toByteArray(), token.toByteArray())) return Route.Fail(401, "Error: bad token")
        if (r.method == "GET" && r.path == "/tools") return Route.Tools
        if (r.method == "POST" && r.path.startsWith("/call/")) {
            val name = r.path.removePrefix("/call/").substringBefore('?')
            if (!PhoneTools.isPhone(name)) return Route.Fail(404, "Error: unknown phone tool '$name'. Run `armanx-phone list`.")
            if (name !in exposed) return Route.Fail(403, "Error: $name is not enabled for online models (the user controls this in «توانایی‌های گوشی»).")
            val args = if (r.body.isBlank()) JSONObject() else com.ayar.agent.agent.JsonRepair.parseObject(r.body) ?: return Route.Fail(400, "Error: the arguments must be a JSON object")
            return Route.Call(name, args)
        }
        return Route.Fail(404, "Error: use GET /tools or POST /call/<tool>")
    }

    fun toolsJson(specs: List<com.ayar.agent.agent.ToolSpec>): String = JSONArray().also { a -> specs.forEach { a.put(it.json().getJSONObject("function")) } }.toString(1)

    fun response(status: Int, body: String): ByteArray {
        val b = body.toByteArray()
        val reason = when (status) { 200 -> "OK"; 400 -> "Bad Request"; 401 -> "Unauthorized"; 403 -> "Forbidden"; 404 -> "Not Found"; 422 -> "Unprocessable"; else -> "Error" }
        return ("HTTP/1.1 $status $reason\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n").toByteArray() + b
    }

    /** The `armanx-phone` command installed in the built-in Linux (bash + curl, both in the base system). */
    const val CLI = """#!/bin/bash
# armanx-phone: Armanx 3.3 phone abilities for online models (only while «اجازه به مدل آنلاین» is on).
# usage: armanx-phone list | armanx-phone call <tool> '<json args>'
CONF=/root/.armanx/phone.json
if [ ! -f "${'$'}CONF" ]; then
  echo "Phone abilities are not allowed for online models (Armanx > توانایی‌های گوشی > «اجازه به مدل آنلاین»)." >&2; exit 2
fi
PORT=${'$'}(sed -n 's/.*"port"[^0-9]*\([0-9]*\).*/\1/p' "${'$'}CONF")
TOKEN=${'$'}(sed -n 's/.*"token"[^"]*"\([^"]*\)".*/\1/p' "${'$'}CONF")
case "${'$'}1" in
  list) curl -sS --noproxy '*' -m 20 -H "X-Armanx-Token: ${'$'}TOKEN" "http://127.0.0.1:${'$'}PORT/tools"; echo ;;
  call)
    [ -n "${'$'}2" ] || { echo "usage: armanx-phone call <tool> '<json args>'" >&2; exit 2; }
    ARGS="${'$'}{3:-{\}}"
    OUT=${'$'}(curl -sS --noproxy '*' -m 400 -w '\n%{http_code}' -H "X-Armanx-Token: ${'$'}TOKEN" -H 'Content-Type: application/json' --data-binary "${'$'}ARGS" "http://127.0.0.1:${'$'}PORT/call/${'$'}2")
    CODE=${'$'}(printf '%s' "${'$'}OUT" | tail -n1); printf '%s\n' "${'$'}OUT" | sed '${'$'}d'
    [ "${'$'}CODE" = "200" ] || exit 1 ;;
  *) echo "usage: armanx-phone list | armanx-phone call <tool> '<json args>'" ;;
esac
"""
}

/**
 * 3.3: online OpenCode models reach the phone tools only through this bridge, and only while «اجازه به مدل آنلاین» is on:
 * an HTTP server on 127.0.0.1 (random port, random token in /root/.armanx/phone.json inside the built-in Linux) and the
 * `armanx-phone` command. Approvals follow the agent's approval mode (SMS, calls and screen control always ask) through a
 * notification with «اجازه»/«رد» and a card on «توانایی‌های گوشی»; no answer in 3 minutes = denied.
 */
object PhoneBridge {
    /** 4.7: the bridge token file is readable / writable by its owner only (0600). */
    fun ownerOnly(f: java.io.File) {
        f.setReadable(false, false); f.setWritable(false, false); f.setExecutable(false, false)
        f.setReadable(true, true); f.setWritable(true, true)
    }

    const val CONF = "/root/.armanx/phone.json"
    const val BIN = "/usr/local/bin/armanx-phone"
    private const val ASK_MS = 3 * 60_000L

    @Volatile private var server: ServerSocket? = null
    @Volatile private var token: String = ""
    private var acceptJob: Job? = null

    class Ask(val id: Int, val call: ToolCall, val risk: com.ayar.agent.agent.Risk, val reply: CompletableDeferred<Boolean>)
    val pending = java.util.concurrent.ConcurrentHashMap<Int, Ask>()
    private val listeners = java.util.concurrent.CopyOnWriteArraySet<() -> Unit>()
    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }
    private fun changed() = android.os.Handler(android.os.Looper.getMainLooper()).post { listeners.forEach { it() } }

    val running: Boolean get() = server != null

    /** Starts / stops the bridge to match the switch, and rewrites the CLI, its config and AGENTS.md. */
    fun sync(ctx: Context) {
        val app = ctx.applicationContext
        val on = PhoneSettings(app).allowOnline
        App.hub.scope.launch(Dispatchers.IO) {
            runCatching {
                val rt = App.server.runtime
                if (on) {
                    if (server == null) start(app)
                    val s = server ?: return@runCatching
                    if (rt.guest("/usr").isDirectory) {
                        rt.guest(BIN).apply { parentFile?.mkdirs(); writeText(BridgeProtocol.CLI); setExecutable(true, false) }
                        rt.guest(CONF).apply { parentFile?.mkdirs(); writeText(JSONObject().put("port", s.localPort).put("token", token).toString()); ownerOnly(this) }
                    }
                } else {
                    stop()
                    runCatching { rt.guest(CONF).delete() }
                }
                if (rt.guest(com.ayar.agent.runtime.GuestSetup.AGENTS_PATH).parentFile?.isDirectory == true)
                    rt.guest(com.ayar.agent.runtime.GuestSetup.AGENTS_PATH).writeText(com.ayar.agent.runtime.GuestSetup.agentsMd(
                        com.ayar.agent.runtime.ToolchainInstaller.present(rt), com.ayar.agent.runtime.ToolkitInstaller.commandsIn(rt), agentsSection(app)))
            }.onFailure { com.ayar.agent.crash.CrashReporter.nonFatal("phone bridge sync", it) }
        }
    }

    /** The AGENTS.md section for online models (empty while the switch is off). */
    fun agentsSection(ctx: Context): String =
        if (!PhoneSettings(ctx).allowOnline) "" else PhonePrompt.agentsSection(PhoneAccess.exposedSpecs(ctx, online = true))

    private fun start(ctx: Context) {
        val s = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        token = com.ayar.agent.runtime.Passwords.random()
        server = s
        acceptJob = App.hub.scope.launch(Dispatchers.IO) {
            while (!s.isClosed) {
                val sock = runCatching { s.accept() }.getOrNull() ?: break
                App.hub.scope.launch(Dispatchers.IO) { runCatching { handle(ctx, sock) }; runCatching { sock.close() } }
            }
        }
        com.ayar.agent.crash.CrashReporter.event("phone bridge on (port ${s.localPort})")
    }

    fun stop() {
        server?.let { runCatching { it.close() } }
        server = null; acceptJob?.cancel(); acceptJob = null; guard.reset()
        pending.values.forEach { it.reply.complete(false) }
    }

    private suspend fun handle(ctx: Context, sock: Socket) {
        sock.soTimeout = 15_000
        val input = BufferedInputStream(sock.getInputStream())
        val head = ByteArrayOutputStream()
        var last4 = 0
        while (head.size() < 16_384) {
            val b = input.read(); if (b < 0) break
            head.write(b); last4 = (last4 shl 8) or b
            if (last4 == 0x0D0A0D0A) break
        }
        val headText = head.toString("UTF-8")
        val len = Regex("(?im)^content-length:\\s*(\\d+)").find(headText)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        if (len > BridgeProtocol.MAX_BODY) { sock.getOutputStream().write(BridgeProtocol.response(400, "Error: body too large")); return }
        val body = ByteArray(len); var got = 0
        while (got < len) { val n = input.read(body, got, len - got); if (n < 0) break; got += n }
        val req = BridgeProtocol.parseHead(headText, String(body, 0, got, Charsets.UTF_8))
            ?: run { sock.getOutputStream().write(BridgeProtocol.response(400, "Error: bad request")); return }
        val exposed = PhoneAccess.exposedSpecs(ctx, online = true)
        val (status, out) = when (val r = BridgeProtocol.route(req, token, exposed.map { it.name }.toSet())) {
            is BridgeProtocol.Route.Fail -> r.status to r.message
            BridgeProtocol.Route.Tools -> 200 to BridgeProtocol.toolsJson(exposed)
            is BridgeProtocol.Route.Call -> {
                sock.soTimeout = 0
                val res = call(ctx, ToolCall("bridge_" + System.currentTimeMillis(), r.tool, r.args))
                (if (res.ok) 200 else 422) to res.output
            }
        }
        sock.getOutputStream().apply { write(BridgeProtocol.response(status, out)); flush() }
    }

    /** 3.5.3: untrusted bridge answers (notifications, screen, clipboard, web) switch later calls to «همیشه بپرس». */
    val guard = com.ayar.agent.agent.BridgeGuard()

    private suspend fun call(ctx: Context, call: ToolCall): ToolResult {
        PhoneArgs.validate(call)?.let { return ToolResult(false, it) }
        val risk = Approval.classify(call, { false }, { false })
        val level = guard.level(ApprovalLevel.from(App.hub.settings.agentApproval))
        if (Approval.needsApproval(level, risk, PhoneTools.get(call.name)?.spec?.readOnly == true)) {
            if (!ask(ctx, call, risk)) return ToolResult(false, "Denied by the user (or no answer within 3 minutes). Do not retry this.")
        }
        val res = PhoneExec(ctx, online = true).run(call)
        return ToolResult(res.ok, guard.after(call.name, res.ok, res.output))
    }

    private suspend fun ask(ctx: Context, call: ToolCall, risk: com.ayar.agent.agent.Risk): Boolean {
        val id = (System.currentTimeMillis() % 100000).toInt() + 40000
        val a = Ask(id, call, risk, CompletableDeferred())
        pending[id] = a; changed()
        val c = App.localized(ctx)
        fun act(allow: Boolean) = PendingIntent.getBroadcast(ctx, id * 2 + if (allow) 1 else 0,
            Intent(ctx, PhoneAskReceiver::class.java).putExtra("id", id).putExtra("allow", allow), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val open = PendingIntent.getActivity(ctx, id, Intent(ctx, com.ayar.agent.ui.PhoneAbilitiesActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        PhoneNotes.post(ctx, id, NotificationCompat.Builder(ctx, PhoneNotes.CH_ASK).setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(c.getString(R.string.ph_ask_title)).setContentText(PhoneUiText.describe(c, call, private = true))
            .setContentIntent(open).setAutoCancel(true).setPriority(NotificationCompat.PRIORITY_HIGH).setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            .addAction(0, c.getString(R.string.ph_ask_allow), act(true)).addAction(0, c.getString(R.string.ph_ask_deny), act(false)))
        return try { withTimeoutOrNull(ASK_MS) { a.reply.await() } ?: false } finally {
            pending.remove(id); PhoneNotes.cancel(ctx, id); changed()
        }
    }

    fun answer(id: Int, allow: Boolean) { pending[id]?.reply?.complete(allow) }
}

class PhoneAskReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        PhoneBridge.answer(intent.getIntExtra("id", -1), intent.getBooleanExtra("allow", false))
    }
}
