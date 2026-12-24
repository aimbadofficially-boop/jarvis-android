package com.jarvis.assistant

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URL
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Computers running the Jarvis companion script (pc/jarvis_pc.py). Call from a background thread. */
object Computers {

    private class Found(val name: String, val ip: String, val mac: String)

    private fun file(ctx: Context) = File(ctx.applicationContext.filesDir, "computers.json")

    private fun load(ctx: Context): JSONObject =
        try { JSONObject(file(ctx).readText()) } catch (e: Exception) { JSONObject() }

    private fun save(ctx: Context, o: JSONObject) = file(ctx).writeText(o.toString())

    private fun key(o: JSONObject, name: String): String? {
        val keys = o.keys().asSequence().toList()
        return keys.firstOrNull { it.equals(name.trim(), true) }
            ?: keys.singleOrNull { name.isBlank() || it.contains(name.trim(), true) }
    }

    private fun discover(): List<Found> {
        val found = LinkedHashMap<String, Found>()
        DatagramSocket().use { s ->
            s.broadcast = true
            s.soTimeout = 500
            val ask = "JARVIS?".toByteArray()
            s.send(DatagramPacket(ask, ask.size, InetAddress.getByName("255.255.255.255"), 8766))
            val end = System.currentTimeMillis() + 2500
            while (System.currentTimeMillis() < end) {
                val p = DatagramPacket(ByteArray(512), 512)
                try { s.receive(p) } catch (e: SocketTimeoutException) { continue }
                val parts = String(p.data, 0, p.length).split("|")
                val ip = p.address.hostAddress ?: continue
                if (parts.size == 3 && parts[0] == "JARVIS") found[ip] = Found(parts[1].take(40), ip, parts[2])
            }
        }
        return found.values.toList()
    }

    fun find(): String {
        val f = discover()
        return if (f.isEmpty()) "No computers answered. Check that jarvis_pc.py is running and both are on the same Wi-Fi."
        else "Found: " + f.joinToString(", ") { "${it.name} (${it.ip})" } + ". To pair, ask for the code shown on that computer."
    }

    private fun send(ip: String, code: String, action: String, value: String): String {
        val body = JSONObject().put("action", action).put("value", value).toString()
        val time = System.currentTimeMillis().toString()
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(code.toByteArray(), "HmacSHA256"))
        val sig = mac.doFinal("$time\n$body".toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) }
        val c = URL("http://$ip:8765/run").openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.connectTimeout = 4000
        c.readTimeout = 8000
        c.doOutput = true
        c.setRequestProperty("X-Time", time)
        c.setRequestProperty("X-Sig", sig)
        c.outputStream.use { it.write(body.toByteArray()) }
        val status = c.responseCode
        val stream = if (status in 200..299) c.inputStream else c.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty().take(200)
        return if (status in 200..299) "Done: $text" else "The computer refused: $text"
    }

    fun pair(ctx: Context, name: String, code: String): String {
        val f = discover()
        val pc = f.firstOrNull { it.name.equals(name.trim(), true) || it.ip == name.trim() }
            ?: f.singleOrNull()
            ?: return "I couldn't tell which computer you mean. Say find computers first."
        val clean = code.lowercase().filter { it.isLetterOrDigit() }
        val result = send(pc.ip, clean, "ping", "")
        if (!result.startsWith("Done")) return "$result Check the code and that the phone and computer clocks are correct."
        val o = load(ctx)
        o.put(pc.name, JSONObject().put("ip", pc.ip).put("mac", pc.mac).put("code", clean))
        save(ctx, o)
        return "Paired with ${pc.name}."
    }

    fun run(ctx: Context, name: String, action: String, value: String): String {
        val o = load(ctx)
        val k = key(o, name) ?: return "No paired computer matches '$name'. Paired: " + list(ctx)
        val pc = o.getJSONObject(k)
        if (action == "wake") return LanTools.wake(pc.getString("mac"))
        return try {
            send(pc.getString("ip"), pc.getString("code"), action, value)
        } catch (e: java.io.IOException) {
            // The computer's address may have changed, so look for it again.
            val now = discover().firstOrNull { it.name.equals(k, true) }
                ?: return "$k isn't answering. It may be off or asleep."
            pc.put("ip", now.ip)
            save(ctx, o)
            send(now.ip, pc.getString("code"), action, value)
        }
    }

    fun list(ctx: Context): String = load(ctx).keys().asSequence().joinToString(", ").ifEmpty { "none" }

    fun forget(ctx: Context, name: String): String {
        val o = load(ctx)
        val k = key(o, name) ?: return "No paired computer called $name."
        o.remove(k)
        save(ctx, o)
        return "Forgot $k."
    }
}
