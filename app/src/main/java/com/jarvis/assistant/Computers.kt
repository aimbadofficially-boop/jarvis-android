package com.jarvis.assistant

import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import org.json.JSONObject
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URL
import java.util.Timer
import kotlin.concurrent.timerTask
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

    /** Wi-Fi and cable networks, even ones without internet. Android won't send local traffic over them unless we bind to them. */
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

    /** The local network that contains [ip], so a request can be sent over it even when it has no internet. */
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

    /** Broadcast addresses of every network this phone is on, including its own hotspot and USB tethering. */
    private fun broadcasts(): List<InetAddress> {
        val out = LinkedHashSet<InetAddress>()
        try {
            java.net.NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().forEach { ni ->
                if (ni.isUp && !ni.isLoopback) ni.interfaceAddresses.forEach { ia -> ia.broadcast?.let { out.add(it) } }
            }
        } catch (e: Exception) {
            // use the general broadcast below
        }
        out.add(InetAddress.getByName("255.255.255.255"))
        return out.toList()
    }

    private fun discover(ctx: Context): List<Found> {
        val found = LinkedHashMap<String, Found>()
        val ask = "JARVIS?".toByteArray()
        val sockets = ArrayList<DatagramSocket>()
        try {
            // One socket per local network (bound to it), plus one plain socket for the phone's own hotspot or tethering.
            for (n in localNetworks(ctx)) {
                try {
                    sockets.add(DatagramSocket().apply { broadcast = true; soTimeout = 300; n.bindSocket(this) })
                } catch (e: Exception) {
                    // skip this network
                }
            }
            sockets.add(DatagramSocket().apply { broadcast = true; soTimeout = 300 })
            for (s in sockets) {
                for (b in broadcasts()) {
                    try { s.send(DatagramPacket(ask, ask.size, b, 8766)) } catch (e: Exception) {}
                }
            }
            val end = System.currentTimeMillis() + 2500
            while (System.currentTimeMillis() < end) {
                for (s in sockets) {
                    val p = DatagramPacket(ByteArray(512), 512)
                    try { s.receive(p) } catch (e: SocketTimeoutException) { continue } catch (e: java.io.IOException) { continue }
                    val parts = String(p.data, 0, p.length).split("|")
                    val ip = p.address.hostAddress ?: continue
                    if (parts.size == 3 && parts[0] == "JARVIS") found[ip] = Found(parts[1].take(40), ip, parts[2])
                }
            }
        } finally {
            sockets.forEach { try { it.close() } catch (e: Exception) {} }
        }
        return found.values.toList()
    }

    fun find(ctx: Context): String {
        val f = discover(ctx)
        return if (f.isEmpty()) "No computers answered. Check that jarvis_pc.py is running, that both are on the same Wi-Fi (or the computer is joined to this phone's hotspot, which needs no internet), and that Windows Firewall allowed Python."
        else "Found: " + f.joinToString(", ") { "${it.name} (${it.ip})" } + ". To pair, ask for the code shown on that computer."
    }

    private class Signed(val time: String, val body: String, val sig: String)

    private fun sign(code: String, action: String, value: String): Signed {
        val body = JSONObject().put("action", action).put("value", value).toString()
        val time = System.currentTimeMillis().toString()
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(code.toByteArray(), "HmacSHA256"))
        val sig = mac.doFinal("$time\n$body".toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) }
        return Signed(time, body, sig)
    }

    private fun send(ctx: Context, ip: String, code: String, action: String, value: String): String {
        val s = sign(code, action, value)
        val url = URL("http://$ip:8765/run")
        val net = networkFor(ctx, ip)
        val c = (if (net != null) net.openConnection(url) else url.openConnection()) as HttpURLConnection
        c.requestMethod = "POST"
        c.connectTimeout = 4000
        c.readTimeout = 8000
        c.doOutput = true
        c.setRequestProperty("X-Time", s.time)
        c.setRequestProperty("X-Sig", s.sig)
        c.outputStream.use { it.write(s.body.toByteArray()) }
        val status = c.responseCode
        val stream = if (status in 200..299) c.inputStream else c.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty().take(200)
        return if (status in 200..299) "Done: $text" else "The computer refused: $text"
    }

    /** Computers paired with this phone in Android's Bluetooth settings. */
    private fun bluetoothDevices(ctx: Context): List<BluetoothDevice> = try {
        ctx.getSystemService(BluetoothManager::class.java)?.adapter?.bondedDevices.orEmpty().toList()
    } catch (e: SecurityException) {
        emptyList()
    }

    private fun sendBluetooth(ctx: Context, address: String, code: String, action: String, value: String): String {
        val device = bluetoothDevices(ctx).firstOrNull { it.address == address }
            ?: throw java.io.IOException("Allow Nearby devices and pair the computer in Bluetooth settings.")
        // jarvis_pc.py listens on channel 4. Python can't advertise a service, so connect to the channel directly.
        val socket = device.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
            .invoke(device, 4) as BluetoothSocket
        val giveUp = Timer().apply { schedule(timerTask { try { socket.close() } catch (e: Exception) {} }, 15000) }
        try {
            socket.connect()
            val s = sign(code, action, value)
            val line = JSONObject().put("time", s.time).put("sig", s.sig).put("body", s.body).toString() + "\n"
            socket.outputStream.write(line.toByteArray())
            val reply = socket.inputStream.bufferedReader().readLine() ?: throw java.io.IOException("No reply.")
            return if (reply.startsWith("OK ")) "Done: " + reply.drop(3) else "The computer refused: $reply"
        } finally {
            giveUp.cancel()
            try { socket.close() } catch (e: Exception) {}
        }
    }

    /** Pairs over Wi-Fi when the computer answers there, otherwise over Bluetooth. */
    fun pair(ctx: Context, name: String, code: String): String {
        val wanted = name.trim()
        val clean = code.lowercase().filter { it.isLetterOrDigit() }
        val onWifi = try { discover(ctx) } catch (e: java.io.IOException) { emptyList<Found>() }
        val wifi = onWifi.firstOrNull { it.name.equals(wanted, true) || it.ip == wanted }
            ?: onWifi.singleOrNull().takeIf { wanted.isEmpty() }
        val bonded = bluetoothDevices(ctx)
        val bt = bonded.firstOrNull { it.name.equals(wifi?.name ?: wanted, true) }
            ?: bonded.filter { it.bluetoothClass?.majorDeviceClass == BluetoothClass.Device.Major.COMPUTER }
                .singleOrNull().takeIf { wanted.isEmpty() || wifi != null }
        val pcName = wifi?.name ?: bt?.name
            ?: return "I can't find that computer. Pair it with this phone in Bluetooth settings, or join the same Wi-Fi."
        val result = try {
            if (wifi != null) send(ctx, wifi.ip, clean, "ping", "") else sendBluetooth(ctx, bt!!.address, clean, "ping", "")
        } catch (e: java.io.IOException) {
            return "$pcName isn't answering. Check that jarvis_pc.py is running on it. ${e.message.orEmpty()}"
        }
        if (!result.startsWith("Done")) return "$result Check the code and both clocks."
        val entry = JSONObject().put("code", clean)
        if (wifi != null) entry.put("ip", wifi.ip).put("mac", wifi.mac)
        if (bt != null) entry.put("bt", bt.address)
        val o = load(ctx)
        o.put(pcName, entry)
        save(ctx, o)
        return "Paired with $pcName over " + (if (wifi != null) "Wi-Fi." else "Bluetooth.")
    }

    /** Tries Wi-Fi first, then Bluetooth. */
    fun run(ctx: Context, name: String, action: String, value: String): String {
        val o = load(ctx)
        val k = key(o, name) ?: return "No paired computer matches '$name'. Paired: " + list(ctx)
        val pc = o.getJSONObject(k)
        val code = pc.getString("code")
        if (action == "wake") {
            val mac = pc.optString("mac")
            return if (mac.isEmpty()) "Pair $k over Wi-Fi first so I can wake it." else LanTools.wake(mac)
        }
        val ip = pc.optString("ip")
        if (ip.isNotEmpty()) {
            try {
                return send(ctx, ip, code, action, value)
            } catch (e: java.io.IOException) {
                // The computer's address may have changed, so look for it again.
                val now = try { discover(ctx).firstOrNull { it.name.equals(k, true) } } catch (x: java.io.IOException) { null }
                if (now != null) {
                    pc.put("ip", now.ip)
                    save(ctx, o)
                    return send(ctx, now.ip, code, action, value)
                }
            }
        }
        val address = pc.optString("bt").ifEmpty {
            bluetoothDevices(ctx).firstOrNull { it.name.equals(k, true) }?.address.orEmpty()
        }
        if (address.isEmpty()) return "$k isn't answering on Wi-Fi, and it isn't paired over Bluetooth."
        return try {
            sendBluetooth(ctx, address, code, action, value)
        } catch (e: java.io.IOException) {
            "$k isn't answering over Bluetooth. Many desktop PCs have no Bluetooth, and jarvis_pc.py prints \"Bluetooth ready\" only if this one does. Joining the PC to this phone's hotspot or plugging in USB tethering works without any internet."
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
