"""Jarvis PC companion. Run it on your computer (Python 3):  python jarvis_pc.py
Works over your home Wi-Fi or Bluetooth."""
import ctypes, hashlib, hmac, json, os, platform, secrets, socket, subprocess, threading, time, uuid, webbrowser
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

CODE_FILE = os.path.join(os.path.expanduser("~"), ".jarvis_pc_code")
NAME = socket.gethostname()[:40]
MAC = ":".join(f"{(uuid.getnode() >> s) & 255:02x}" for s in range(40, -1, -8))
SYSTEM = platform.system()
used = {}


def load_code():
    if os.path.exists(CODE_FILE):
        with open(CODE_FILE) as f:
            return f.read().strip()
    code = secrets.token_hex(6)
    with open(CODE_FILE, "w") as f:
        f.write(code)
    return code


CODE = load_code()
KEYS = {"play_pause": 0xB3, "next": 0xB0, "previous": 0xB1,
        "volume_up": 0xAF, "volume_down": 0xAE, "mute": 0xAD}
POWER = {
    "Windows": {"lock": "rundll32.exe user32.dll,LockWorkStation",
                "sleep": "rundll32.exe powrprof.dll,SetSuspendState 0,1,0",
                "shutdown": "shutdown /s /t 10", "restart": "shutdown /r /t 10"},
    "Darwin": {"lock": "pmset displaysleepnow", "sleep": "pmset sleepnow",
               "shutdown": "osascript -e 'tell app \"System Events\" to shut down'",
               "restart": "osascript -e 'tell app \"System Events\" to restart'"},
    "Linux": {"lock": "loginctl lock-session", "sleep": "systemctl suspend",
              "shutdown": "systemctl poweroff", "restart": "systemctl reboot"},
}


def run(action, value):
    if action == "ping":
        return "ready"
    if action == "open_url":
        if not value.startswith(("http://", "https://")):
            raise ValueError("only web links can be opened")
        webbrowser.open(value)
        return "opened"
    if action in KEYS:
        if SYSTEM != "Windows":
            raise ValueError("media and volume keys work on Windows only")
        ctypes.windll.user32.keybd_event(KEYS[action], 0, 1, 0)
        ctypes.windll.user32.keybd_event(KEYS[action], 0, 3, 0)
        return action
    command = POWER.get(SYSTEM, {}).get(action)
    if not command:
        raise ValueError("unknown action")
    threading.Timer(1, lambda: subprocess.run(command, shell=True)).start()
    return action


def handle(stamp, sig, body):
    """Checks the signature made with the pairing code, then runs the command."""
    good = hmac.new(CODE.encode(), f"{stamp}\n{body}".encode(), hashlib.sha256).hexdigest()
    now = time.time()
    if not hmac.compare_digest(sig.encode(), good.encode()) or abs(now - int(stamp) / 1000) > 90 or sig in used:
        time.sleep(1)
        raise PermissionError("wrong code or clock")
    used[sig] = now
    for old in [s for s, t in list(used.items()) if now - t > 200]:
        used.pop(old, None)
    data = json.loads(body)
    return run(data.get("action", ""), data.get("value", ""))


def bluetooth_server():
    try:
        server = socket.socket(socket.AF_BLUETOOTH, socket.SOCK_STREAM, socket.BTPROTO_RFCOMM)
        server.bind(("00:00:00:00:00:00", 4))
        server.listen(1)
    except (AttributeError, OSError) as e:
        code = getattr(e, "winerror", None) or getattr(e, "errno", None)
        print(f"Bluetooth is not available on this computer ({e}).")
        if code in (10050, 10049, 10047, 10051, 97, 19, 99):
            print("This usually means the PC has no Bluetooth adapter, or it is switched off or has no driver.")
        print("That's fine: Jarvis still works over Wi-Fi. If the phone has no internet, turn on the phone's")
        print("hotspot (or USB tethering) and join this PC to it. No internet is needed for that.")
        return
    print("Bluetooth ready")
    while True:
        try:
            client, _ = server.accept()
            with client:
                client.settimeout(10)
                line = b""
                while not line.endswith(b"\n") and len(line) < 4000:
                    part = client.recv(1024)
                    if not part:
                        break
                    line += part
                try:
                    m = json.loads(line)
                    answer = "OK " + handle(m["time"], m["sig"], m["body"])
                except Exception as e:
                    answer = f"ERROR {e}"
                client.sendall((answer + "\n").encode())
                time.sleep(0.5)
        except OSError:
            time.sleep(1)


class Handler(BaseHTTPRequestHandler):
    def reply(self, status, text):
        self.send_response(status)
        self.end_headers()
        self.wfile.write(text.encode())

    def do_POST(self):
        try:
            length = int(self.headers.get("Content-Length", 0))
            if self.path != "/run" or length > 4000:
                return self.reply(404, "not found")
            body = self.rfile.read(length).decode()
            stamp = self.headers.get("X-Time", "")
            sig = self.headers.get("X-Sig", "")
            self.reply(200, handle(stamp, sig, body))
        except PermissionError as e:
            self.reply(403, str(e))
        except Exception as e:
            self.reply(400, str(e))


def local_ips():
    """This computer's addresses, so you can see which network the phone should be on."""
    found = set()
    try:
        for info in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET):
            if not info[4][0].startswith("127."):
                found.add(info[4][0])
    except OSError:
        pass
    try:
        probe = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        probe.connect(("10.255.255.255", 1))
        found.add(probe.getsockname()[0])
        probe.close()
    except OSError:
        pass
    return sorted(found)


def discovery():
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        s.bind(("", 8766))
    except OSError as e:
        print(f"Could not start phone discovery ({e}). Is another copy of jarvis_pc.py already running?")
        return
    while True:
        try:
            data, address = s.recvfrom(64)
            if data == b"JARVIS?":
                s.sendto(f"JARVIS|{NAME}|{MAC}".encode(), address)
        except OSError:
            pass


def main():
    threading.Thread(target=discovery, daemon=True).start()
    threading.Thread(target=bluetooth_server, daemon=True).start()
    print(f"Jarvis companion running on '{NAME}'")
    print(f"Pairing code: {CODE}")
    ips = local_ips()
    if ips:
        print("This computer's network addresses: " + ", ".join(ips))
    print("Phone and computer must be on the same network (home Wi-Fi, USB tethering or hotspot). No internet needed.")
    try:
        ThreadingHTTPServer(("", 8765), Handler).serve_forever()
    except OSError as e:
        print(f"Could not start: {e}")
        print("Is another copy of jarvis_pc.py already running? Close it and try again.")
        input("Press Enter to close...")
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    try:
        main()
    except Exception as e:
        print(f"Crashed: {e}")
        input("Press Enter to close...")
