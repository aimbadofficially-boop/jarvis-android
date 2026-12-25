package com.jarvis.assistant

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Computers running the Jarvis PC app. Pairing is just the code the PC shows: no Wi-Fi search, no Bluetooth.
 * Commands go two ways: straight to the PC when it is reachable (same Wi-Fi or a USB-tethering cable), and otherwise
 * through a free internet relay (ntfy.sh), so it works with no Wi-Fi at all. The relay only carries messages that are
 * encrypted and signed with the pairing code. Call from a background thread.
 */
object Computers {

    private const val RELAY = "https://ntfy.sh/"

    private fun file(ctx: Context) = File(ctx.applicationContext.filesDir, "computers.json")

    private fun load(ctx: Context): JSONObject =
        try { JSONObject(file(ctx).readText()) } catch (e: Exception) { JSONObject() }

    private fun save(ctx: Context, o: JSONObject) = file(ctx).writeText(o.toString())

    private fun key(o: JSONObject, name: String): String? {
        val keys = o.keys().asSequence().toList()
        return keys.firstOrNull { it.equals(name.trim(), true) }
            ?: keys.singleOrNull { name.isBlank() || it.contains(name.trim(), true) }
    }

    // ---------------- codes, signing, encryption ----------------

    private fun hmac(code: String, label: String): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(code.toByteArray(), "HmacSHA256"))
        return mac.doFinal(label.toByteArray())
    }

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun topic(code: String) = "jarvis-" + hex(hmac(code, "jarvis-topic")).take(32)

    private fun seal(code: String, plain: ByteArray): String {
        val nonce = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(hmac(code, "jarvis-key"), "AES"), GCMParameterSpec(128, nonce))
        return Base64.encodeToString(nonce + c.doFinal(plain), Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
    }

    private fun unseal(code: String, text: String): ByteArray? = try {
        val raw = Base64.decode(text.trim(), Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(hmac(code, "jarvis-key"), "AES"), GCMParameterSpec(128, raw.copyOfRange(0, 12)))
        c.doFinal(raw, 12, raw.size - 12)
    } catch (e: Exception) {
        null
    }

    // ---------------- direct path (same Wi-Fi or USB tethering) ----------------

    private fun localNetworks(ctx: Context): List<Network> {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return emptyList()
        return cm.allNetworks.filter {
            val c = cm.getNetworkCapabilities(it)
            c != null && (c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
        }
    }

    private fun ipv4(ip: String): Long? {
        val p = ip.split(".").mapNotNull { it.toIntOrNull() }
        return if (p.size == 4 && p.all { it in 0..255 }) p.fold(0L) { a, b -> a * 256 + b } else null
    }

    /** A local network that contains [ip]. Android won't send local traffic over a network without internet unless we use it explicitly. */
    private fun networkFor(ctx: Context, ip: String): Network? {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return null
        val target = ipv4(ip) ?: return null
        return localNetworks(ctx).firstOrNull { n ->
            cm.getLinkProperties(n)?.linkAddresses.orEmpty().any { la ->
                val mine = la.address.hostAddress?.let { ipv4(it) }
                val bits = la.prefixLength
                mine != null && bits in 8..30 && (mine shr (32 - bits)) == (target shr (32 - bits))
            }
        }
    }

    private fun sendDirect(ctx: Context, ip: String, code: String, action: String, value: String, wait: Int = 8000, connect: Int = 1500): String {
        val body = JSONObject().put("action", action).put("value", value).toString()
        val time = System.currentTimeMillis().toString()
        val sig = hex(hmac(code, "$time\n$body"))
        val url = URL("http://$ip:8765/run")
        val net = networkFor(ctx, ip)
        if (net == null) {
            // A USB-tethering cable (or hotspot) this phone provides has no Android "network" object, so send from that
            // connection's own address instead of trusting the default route.
            val (status, text) = rawPost(localAddrFor(ip), ip, mapOf("X-Time" to time, "X-Sig" to sig), body.toByteArray(), connect, wait)
            if (status !in 200..299) throw Refused(text.take(600))
            return text.take(600)
        }
        val c = net.openConnection(url) as HttpURLConnection
        c.requestMethod = "POST"
        c.connectTimeout = connect
        c.readTimeout = wait
        c.doOutput = true
        c.setRequestProperty("X-Time", time)
        c.setRequestProperty("X-Sig", sig)
        c.outputStream.use { it.write(body.toByteArray()) }
        val status = c.responseCode
        val text = (if (status in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty().take(600)
        if (status !in 200..299) throw Refused(text)
        return text
    }

    private class Refused(m: String) : java.io.IOException(m)

    /** This phone's own address on the network that contains [ip], if any. */
    private fun localAddrFor(ip: String): java.net.InetAddress? {
        val target = ipv4(ip) ?: return null
        try {
            for (ni in java.net.NetworkInterface.getNetworkInterfaces().toList()) {
                if (!ni.isUp || ni.isLoopback) continue
                for (ia in ni.interfaceAddresses) {
                    val a = ia.address as? java.net.Inet4Address ?: continue
                    val mine = ipv4(a.hostAddress ?: continue) ?: continue
                    val bits = ia.networkPrefixLength.toInt()
                    if (bits in 8..30 && (mine shr (32 - bits)) == (target shr (32 - bits))) return a
                }
            }
        } catch (e: Exception) {
            // fall through
        }
        return null
    }

    /** A plain HTTP POST over a socket bound to [local], for networks Android doesn't route by default. */
    private fun rawPost(local: java.net.InetAddress?, ip: String, headers: Map<String, String>, body: ByteArray, connect: Int, wait: Int): Pair<Int, String> {
        val s = java.net.Socket()
        try {
            if (local != null) s.bind(java.net.InetSocketAddress(local, 0))
            s.connect(java.net.InetSocketAddress(ip, 8765), connect)
            s.soTimeout = wait
            val head = StringBuilder("POST /run HTTP/1.1\r\nHost: $ip:8765\r\nConnection: close\r\nContent-Length: ${body.size}\r\n")
            headers.forEach { head.append(it.key).append(": ").append(it.value).append("\r\n") }
            head.append("\r\n")
            val out = s.getOutputStream()
            out.write(head.toString().toByteArray())
            out.write(body)
            out.flush()
            val raw = s.getInputStream().readBytes().toString(Charsets.UTF_8)
            val status = raw.substringBefore("\r\n").split(" ").getOrNull(1)?.toIntOrNull() ?: 0
            val heads = raw.substringBefore("\r\n\r\n").lowercase()
            var text = raw.substringAfter("\r\n\r\n", "")
            if (heads.contains("transfer-encoding: chunked")) {
                val sb = StringBuilder()
                var rest = text
                while (rest.isNotEmpty()) {
                    val len = rest.substringBefore("\r\n").trim().toIntOrNull(16) ?: break
                    if (len == 0) break
                    rest = rest.substringAfter("\r\n")
                    sb.append(rest.take(len))
                    rest = rest.drop(len + 2)
                }
                text = sb.toString()
            }
            return status to text
        } finally {
            try { s.close() } catch (e: Exception) {}
        }
    }

    // ---------------- relay path (works with no Wi-Fi) ----------------

    private fun http(method: String, url: String, body: String? = null, timeout: Int = 15000): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = timeout
        c.readTimeout = timeout
        if (body != null) {
            c.doOutput = true
            c.outputStream.use { it.write(body.toByteArray()) }
        }
        val status = c.responseCode
        val text = (if (status in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (status !in 200..299) throw java.io.IOException("The relay answered $status.")
        return text
    }

    private fun sendRelay(code: String, action: String, value: String, wait: Long = 25000): String {
        val id = ByteArray(8).also { SecureRandom().nextBytes(it) }.let { hex(it) }
        val cmd = JSONObject().put("t", "cmd").put("id", id).put("time", System.currentTimeMillis())
            .put("action", action).put("value", value)
        val sent = JSONObject(http("POST", RELAY + topic(code), seal(code, cmd.toString().toByteArray())))
        val since = sent.optString("id")
        val end = System.currentTimeMillis() + wait
        while (System.currentTimeMillis() < end) {
            Thread.sleep(900)
            val lines = http("GET", RELAY + topic(code) + "/json?poll=1&since=$since", timeout = 10000).lines().filter { it.isNotBlank() }
            for (l in lines) {
                val m = try { JSONObject(l) } catch (e: Exception) { continue }
                if (m.optString("event") != "message") continue
                val plain = unseal(code, m.optString("message")) ?: continue
                val r = try { JSONObject(String(plain)) } catch (e: Exception) { continue }
                if (r.optString("t") == "res" && r.optString("id") == id) {
                    if (r.optBoolean("ok")) return r.optString("text")
                    throw Refused(r.optString("text"))
                }
            }
        }
        throw java.io.IOException("The computer didn't answer. Is the Jarvis PC app open and online?")
    }

    /** Direct first, because it is quicker, then the internet relay. */
    private fun send(ctx: Context, pc: JSONObject?, code: String, action: String, value: String): String {
        val slow = action == "chat"
        val ips = pc?.optJSONArray("ips")
        if (ips != null) {
            for (k in 0 until ips.length()) {
                try { return sendDirect(ctx, ips.getString(k), code, action, value, if (slow) 70000 else 8000) }
                catch (e: Refused) { throw e }
                catch (e: java.io.IOException) { /* not reachable that way */ }
            }
        }
        return sendRelay(code, action, value, if (slow) 70000L else 25000L)
    }

    // ---------------- public ----------------

    /** Looks for the PC on the networks this phone is on (same Wi-Fi, hotspot or USB cable), for when there is no internet. */
    private var scanNote = ""

    private fun scanLocal(ctx: Context, code: String): String? {
        scanNote = ""
        val bases = LinkedHashSet<String>()
        try {
            java.net.NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().forEach { ni ->
                if (ni.isUp && !ni.isLoopback) ni.interfaceAddresses.forEach { ia ->
                    val a = ia.address
                    if (a is java.net.Inet4Address && ia.networkPrefixLength <= 30) bases.add(a.hostAddress!!.substringBeforeLast("."))
                }
            }
        } catch (e: Exception) {
            return null
        }
        val hosts = bases.flatMap { b -> (1..254).map { "$b.$it" } }
        if (hosts.isEmpty()) { scanNote = "This phone isn't on any local network (no Wi-Fi, hotspot or USB tethering found)."; return null }
        val seenRefused = java.util.concurrent.atomic.AtomicReference<String?>(null)
        val seenOpen = java.util.concurrent.atomic.AtomicReference<String?>(null)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(48)
        val found = java.util.concurrent.atomic.AtomicReference<String?>(null)
        try {
            val jobs = hosts.map { ip ->
                pool.submit {
                    if (found.get() == null) try {
                        val r = sendDirect(ctx, ip, code, "ping", "", wait = 2500, connect = 350)
                        if (r.startsWith("{")) found.compareAndSet(null, r)
                    } catch (e: Refused) {
                        seenRefused.compareAndSet(null, ip)
                    } catch (e: Exception) {
                        // not the computer
                    }
                }
            }
            jobs.forEach { try { it.get(20, java.util.concurrent.TimeUnit.SECONDS) } catch (e: Exception) {} }
        } finally {
            pool.shutdownNow()
        }
        scanNote = if (found.get() != null) "" else if (seenRefused.get() != null)
            "I found a Jarvis PC at ${seenRefused.get()} but it refused the code. Check the code is exact and that the phone's and PC's clocks are within a few minutes."
        else "I looked on ${bases.joinToString(", ") { "$it.x" }} and nothing answered on port 8765. On the PC, open Jarvis.exe, say yes to the Windows firewall (Allow access) or the admin prompt, and keep the app open."
        return found.get()
    }

    /** Pairs with the PC that shows [code]. Uses the internet relay, or the local network if there is no internet. */
    fun pair(ctx: Context, code: String): String {
        val clean = code.lowercase().filter { it.isLetterOrDigit() }
        if (clean.length < 12) return "That code looks too short. Read the whole code from the Jarvis PC app."
        val info = try {
            var text: String? = null
            var relayErr: Exception? = null
            if (Net.online(ctx)) {
                try { text = sendRelay(clean, "ping", "") } catch (e: Refused) { throw e } catch (e: Exception) { relayErr = e }
            }
            if (text == null) text = scanLocal(ctx, clean)
            if (text == null) throw java.io.IOException((if (relayErr != null) "The internet route failed (${relayErr.message}). " else "There is no internet on this phone. ") + scanNote)
            JSONObject(text)
        } catch (e: Refused) {
            return "The computer refused: ${e.message}"
        } catch (e: java.io.IOException) {
            return "I couldn't reach a computer with that code. Check that the Jarvis PC app is open, the code is exact, and both the phone and the computer are online. ${e.message.orEmpty()}"
        } catch (e: Exception) {
            return "The computer answered something I didn't understand. Update the Jarvis PC app and try again."
        }
        val name = info.optString("name").ifEmpty { "My computer" }
        val entry = JSONObject().put("code", clean).put("ips", info.optJSONArray("ips") ?: JSONArray())
        info.optString("mac").takeIf { it.isNotEmpty() }?.let { entry.put("mac", it) }
        val o = load(ctx)
        o.put(name, entry)
        save(ctx, o)
        return "Paired with $name."
    }

    fun run(ctx: Context, name: String, action: String, value: String): String {
        val o = load(ctx)
        val k = key(o, name) ?: return "No paired computer matches '$name'. Paired: " + list(ctx)
        val pc = o.getJSONObject(k)
        if (action == "wake") {
            val mac = pc.optString("mac")
            return if (mac.isEmpty()) "I don't have $k's network address to wake it." else LanTools.wake(mac)
        }
        return try {
            "Done: " + send(ctx, pc, pc.getString("code"), action, value)
        } catch (e: Refused) {
            "The computer refused: ${e.message}"
        } catch (e: java.io.IOException) {
            "$k isn't answering. It may be off, asleep or offline. ${e.message.orEmpty()}"
        }
    }

    /** True if a paired computer asked this phone to ring ("find my phone"). Call from a background thread. */
    fun pollRing(ctx: Context): Boolean {
        val o = load(ctx)
        val p = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
        var ring = false
        for (k in o.keys().asSequence().toList()) {
            val code = o.getJSONObject(k).optString("code")
            if (code.isEmpty()) continue
            val sk = "ring_since_" + code.take(8)
            val since = p.getString(sk, null) ?: (System.currentTimeMillis() / 1000 - 120).toString()
            val text = try { http("GET", RELAY + topic(code) + "/json?poll=1&since=$since", timeout = 10000) } catch (e: Exception) { continue }
            var last = since
            for (l in text.lines().filter { it.isNotBlank() }) {
                val m = try { JSONObject(l) } catch (e: Exception) { continue }
                if (m.optString("event") != "message") continue
                last = m.optString("id", last)
                val plain = unseal(code, m.optString("message")) ?: continue
                val r = try { JSONObject(String(plain)) } catch (e: Exception) { continue }
                if (r.optString("t") != "ring") continue
                val id = r.optString("id")
                val seen = p.getStringSet("ring_seen", emptySet()).orEmpty()
                if (Math.abs(System.currentTimeMillis() - r.optLong("time")) < 120_000 && id.isNotEmpty() && id !in seen) {
                    p.edit().putStringSet("ring_seen", (seen + id).toList().takeLast(20).toSet()).apply()
                    ring = true
                }
            }
            p.edit().putString(sk, last).apply()
        }
        return ring
    }

    fun hasAny(ctx: Context): Boolean = load(ctx).length() > 0

    fun list(ctx: Context): String = load(ctx).keys().asSequence().joinToString(", ").ifEmpty { "none" }

    fun forget(ctx: Context, name: String): String {
        val o = load(ctx)
        val k = key(o, name) ?: return "No paired computer called $name."
        o.remove(k)
        save(ctx, o)
        return "Forgot $k."
    }
}
