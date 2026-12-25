package main

// The phone companion. The phone pairs with the code shown in this app and sends commands two ways:
//  1. Directly, if the phone can reach this PC on the same Wi-Fi or over a USB-tethering cable (fast).
//  2. Through a free internet relay (ntfy.sh), so it also works with no Wi-Fi at all, for example a PC on a
//     network cable and a phone on mobile data. Everything on the relay is encrypted and signed with the
//     pairing code, so the relay cannot read or fake commands.
// There is no Wi-Fi search and no Bluetooth any more: pairing is just the code.

import (
	"bufio"
	"bytes"
	"crypto/aes"
	"crypto/cipher"
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"io"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"time"
)

const relayURL = "https://ntfy.sh/"

var usedMu sync.Mutex
var used = map[string]time.Time{}

var companionCode string

func derive(label string) []byte {
	h := hmac.New(sha256.New, []byte(companionCode))
	h.Write([]byte(label))
	return h.Sum(nil)
}

func topic() string { return "jarvis-" + hex.EncodeToString(derive("jarvis-topic"))[:32] }

func seal(plain []byte) (string, error) {
	blk, err := aes.NewCipher(derive("jarvis-key"))
	if err != nil {
		return "", err
	}
	g, err := cipher.NewGCM(blk)
	if err != nil {
		return "", err
	}
	nonce := make([]byte, g.NonceSize())
	if _, err := io.ReadFull(rand.Reader, nonce); err != nil {
		return "", err
	}
	return base64.RawURLEncoding.EncodeToString(g.Seal(nonce, nonce, plain, nil)), nil
}

func unseal(s string) ([]byte, error) {
	raw, err := base64.RawURLEncoding.DecodeString(strings.TrimSpace(s))
	if err != nil {
		return nil, err
	}
	blk, err := aes.NewCipher(derive("jarvis-key"))
	if err != nil {
		return nil, err
	}
	g, err := cipher.NewGCM(blk)
	if err != nil || len(raw) < g.NonceSize() {
		return nil, io.ErrUnexpectedEOF
	}
	return g.Open(nil, raw[:g.NonceSize()], raw[g.NonceSize():], nil)
}

// fresh returns false for a stale or repeated request.
func fresh(id string, ms int64) bool {
	age := time.Since(time.UnixMilli(ms)).Abs()
	usedMu.Lock()
	defer usedMu.Unlock()
	_, seen := used[id]
	for k, t := range used {
		if time.Since(t) > 400*time.Second {
			delete(used, k)
		}
	}
	if seen || age > 300*time.Second {
		return false
	}
	used[id] = time.Now()
	return true
}

func localIPs() []string {
	var out []string
	ifs, _ := net.InterfaceAddrs()
	for _, a := range ifs {
		if n, ok := a.(*net.IPNet); ok && !n.IP.IsLoopback() && n.IP.To4() != nil && !n.IP.IsLinkLocalUnicast() {
			out = append(out, n.IP.String())
		}
	}
	return out
}

func macAddr() string {
	ifs, _ := net.Interfaces()
	for _, i := range ifs {
		if i.Flags&net.FlagUp != 0 && i.Flags&net.FlagLoopback == 0 && len(i.HardwareAddr) == 6 {
			return i.HardwareAddr.String()
		}
	}
	return ""
}

// execute runs one command from the phone and returns the text to send back.
func execute(action, value string) (string, error) {
	switch {
	case action == "ping":
		name, _ := os.Hostname()
		b, _ := json.Marshal(M{"ready": true, "name": clip(name, 40), "mac": macAddr(), "ips": localIPs()})
		return string(b), nil
	case action == "find":
		go findMe()
		return "ringing", nil
	case action == "open_url" && web(value):
		shellOpen(value)
		return "opened", nil
	case action == "chat":
		// The phone is this computer's microphone: its words are shown here and answered here.
		noteMu.Lock()
		notes = append(notes, ">"+clip(value, 500))
		noteMu.Unlock()
		reply, err := chat(value)
		if err != nil {
			reply = "Sorry boss: " + err.Error()
		}
		noteMu.Lock()
		notes = append(notes, reply)
		noteMu.Unlock()
		return reply, nil
	default:
		if err := control(action); err != nil {
			return "", err
		}
		return action, nil
	}
}

func startCompanion() string {
	home, _ := os.UserHomeDir()
	f := filepath.Join(home, ".jarvis_pc_code")
	b, _ := os.ReadFile(f)
	code := strings.TrimSpace(string(b))
	if len(code) < 16 {
		// A longer code protects the internet relay. Phones paired with an older code need to pair again.
		code = random(8)
		os.WriteFile(f, []byte(code), 0600)
	}
	companionCode = code

	// Direct path: same Wi-Fi or a USB-tethering cable.
	mux := http.NewServeMux()
	mux.HandleFunc("/run", func(w http.ResponseWriter, r *http.Request) {
		body, _ := io.ReadAll(io.LimitReader(r.Body, 4000))
		stamp, sig := r.Header.Get("X-Time"), r.Header.Get("X-Sig")
		h := hmac.New(sha256.New, []byte(code))
		h.Write([]byte(stamp + "\n" + string(body)))
		ms, _ := strconv.ParseInt(stamp, 10, 64)
		if !hmac.Equal([]byte(sig), []byte(hex.EncodeToString(h.Sum(nil)))) || !fresh(sig, ms) {
			time.Sleep(time.Second)
			http.Error(w, "wrong code or clock", 403)
			return
		}
		var in struct{ Action, Value string }
		json.Unmarshal(body, &in)
		out, err := execute(in.Action, in.Value)
		if err != nil {
			http.Error(w, err.Error(), 400)
			return
		}
		w.Write([]byte(out))
	})
	go http.ListenAndServe(":8765", mux)

	go ensureFirewall()
	go relayLoop()
	return code
}

type ntfyMsg struct {
	ID      string `json:"id"`
	Event   string `json:"event"`
	Message string `json:"message"`
}

// findPhone asks the paired phone to ring loudly. The message is encrypted and signed like every other one.
func findPhone() {
	b, _ := json.Marshal(M{"t": "ring", "id": random(8), "time": time.Now().UnixMilli()})
	if s, err := seal(b); err == nil {
		publish(s)
	}
}

func publish(msg string) {
	req, _ := http.NewRequest("POST", relayURL+topic(), strings.NewReader(msg))
	c := http.Client{Timeout: 15 * time.Second}
	if r, err := c.Do(req); err == nil {
		r.Body.Close()
	}
}

// relayLoop listens for commands from the phone on the internet relay. Only commands made after the app started are heard.
func relayLoop() {
	since := strconv.FormatInt(time.Now().Unix(), 10)
	for {
		req, _ := http.NewRequest("GET", relayURL+topic()+"/json?since="+since, nil)
		c := http.Client{} // no timeout: this stays open and receives messages as they arrive
		r, err := c.Do(req)
		if err != nil {
			time.Sleep(5 * time.Second)
			continue
		}
		sc := bufio.NewScanner(r.Body)
		sc.Buffer(make([]byte, 0, 16384), 16384)
		for sc.Scan() {
			var m ntfyMsg
			if json.Unmarshal(sc.Bytes(), &m) != nil || m.Event != "message" {
				continue
			}
			since = m.ID
			go handleRelay(m.Message)
		}
		r.Body.Close()
		time.Sleep(2 * time.Second)
	}
}

func handleRelay(msg string) {
	plain, err := unseal(msg)
	if err != nil {
		return // not for us, or not signed with our code
	}
	var in struct {
		T, ID, Action, Value string
		Time                 int64
	}
	if json.Unmarshal(plain, &in) != nil || in.T != "cmd" || in.ID == "" || !fresh(in.ID, in.Time) {
		return
	}
	text, err := execute(in.Action, in.Value)
	res := M{"t": "res", "id": in.ID, "ok": err == nil, "text": text}
	if err != nil {
		res["text"] = err.Error()
	}
	b, _ := json.Marshal(res)
	if s, e := seal(b); e == nil {
		publish(s)
	}
}

var _ = bytes.NewReader
