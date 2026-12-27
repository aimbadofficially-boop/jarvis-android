package main

import (
	"fmt"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"
	"unsafe"
)

// Game control: Jarvis looks at the screen, then moves the mouse and presses keys, like a (slow) player.
// It only works inside a play session the user approved, with a time limit, a Stop button and a
// mouse-to-the-top-left-corner emergency stop.

var (
	gameMu     sync.Mutex
	gameUntil  time.Time
	gameStop   bool
	gameGoal   string
	gamePlayed bool // a play session ran during this chat message
)

func roundLimit() int {
	if gameOn() {
		return 80
	}
	return 8
}

func gameOn() bool {
	gameMu.Lock()
	defer gameMu.Unlock()
	return time.Now().Before(gameUntil) && !gameStop
}

func gameStopped() bool {
	gameMu.Lock()
	defer gameMu.Unlock()
	return gameStop
}

func stopGame() {
	gameMu.Lock()
	gameStop = true
	gameUntil = time.Time{}
	gameMu.Unlock()
}

func clearGameStop() {
	gameMu.Lock()
	gameStop = false
	gameMu.Unlock()
}

func init() {
	tools = append(tools,
		tool("play_game", "Start playing a game on this PC for the user: you will see the screen and use the mouse and keyboard. goal is what to do in the game. minutes is the time limit (1-30). The user confirms first. The game window must already be open.", "goal", "minutes"),
		tool("game_screen", "Take a screenshot of the game. Coordinates for game_click are pixels in this 1280-wide picture."),
		tool("game_click", "Click at x,y (pixels in the 1280-wide screenshot). button is left or right. clicks is 1 or 2. Returns a new screenshot.", "x", "y", "button", "clicks"),
		tool("game_key", "Press keys in the game. keys is one key or a combo joined with +, like w, space, enter, shift+w, ctrl+c, up, f5, esc. hold_ms is how long to hold it, 0 for a tap, max 5000. Returns a new screenshot.", "keys", "hold_ms"),
		tool("game_look", "Move the mouse by dx,dy pixels relative to where it is, to turn the camera in a 3D game. Returns a new screenshot.", "dx", "dy"),
		tool("game_scroll", "Scroll the mouse wheel. amount is positive to scroll up and negative to scroll down, in notches. Returns a new screenshot.", "amount"),
		tool("game_wait", "Wait for the game to do something, up to 5000 milliseconds. Returns a new screenshot.", "ms"),
		tool("stop_game", "Stop playing and give the controls back to the user."),
	)
}

var (
	pGetCursorPos = user32.NewProc("GetCursorPos")
	pSetCursorPos = user32.NewProc("SetCursorPos")
	pMouseEvent   = user32.NewProc("mouse_event")
	pSendInput    = user32.NewProc("SendInput")
	pMapVK        = user32.NewProc("MapVirtualKeyW")
	pMetrics      = user32.NewProc("GetSystemMetrics")
	pForeground   = user32.NewProc("GetForegroundWindow")
	pWindowTextW  = user32.NewProc("GetWindowTextW")
)

type kbInput struct {
	typ   uint32
	_     uint32
	vk    uint16
	scan  uint16
	flags uint32
	time  uint32
	extra uintptr
	_     [8]byte
}

const (
	keyExtended = 0x1
	keyKeyUp    = 0x2
	keyScan     = 0x8
)

var vkNames = map[string]uint16{
	"space": 0x20, "enter": 0x0D, "return": 0x0D, "esc": 0x1B, "escape": 0x1B, "tab": 0x09, "backspace": 0x08,
	"shift": 0xA0, "ctrl": 0xA2, "control": 0xA2, "alt": 0xA4,
	"left": 0x25, "up": 0x26, "right": 0x27, "down": 0x28,
	"home": 0x24, "end": 0x23, "pageup": 0x21, "pagedown": 0x22, "insert": 0x2D, "delete": 0x2E,
}

func vkOf(name string) (uint16, bool) {
	name = strings.ToLower(strings.TrimSpace(name))
	if v, ok := vkNames[name]; ok {
		return v, true
	}
	if len(name) == 1 {
		c := name[0]
		if c >= 'a' && c <= 'z' {
			return uint16(c-'a') + 0x41, true
		}
		if c >= '0' && c <= '9' {
			return uint16(c-'0') + 0x30, true
		}
	}
	if strings.HasPrefix(name, "f") {
		if n, err := strconv.Atoi(name[1:]); err == nil && n >= 1 && n <= 12 {
			return uint16(0x70 + n - 1), true
		}
	}
	return 0, false
}

func isExtended(vk uint16) bool {
	switch vk {
	case 0x25, 0x26, 0x27, 0x28, 0x24, 0x23, 0x21, 0x22, 0x2D, 0x2E:
		return true
	}
	return false
}

func sendKey(vk uint16, up bool) {
	scan, _, _ := pMapVK.Call(uintptr(vk), 0)
	in := kbInput{typ: 1, vk: 0, scan: uint16(scan), flags: keyScan}
	if isExtended(vk) {
		in.flags |= keyExtended
	}
	if up {
		in.flags |= keyKeyUp
	}
	pSendInput.Call(1, uintptr(unsafe.Pointer(&in)), unsafe.Sizeof(in))
}

func foregroundTitle() string {
	h, _, _ := pForeground.Call()
	buf := make([]uint16, 256)
	pWindowTextW.Call(h, uintptr(unsafe.Pointer(&buf[0])), 256)
	return syscall.UTF16ToString(buf)
}

func cursor() (int, int) {
	var p struct{ x, y int32 }
	pGetCursorPos.Call(uintptr(unsafe.Pointer(&p)))
	return int(p.x), int(p.y)
}

func screenW() int { w, _, _ := pMetrics.Call(0); return int(w) }

// guard returns a refusal message if game control must not act right now.
func guard() string {
	if !gameOn() {
		return "Game control isn't on. Use play_game first, with the user's okay."
	}
	if x, y := cursor(); x <= 1 && y <= 1 {
		stopGame()
		return "The user moved the mouse to the corner: stopped."
	}
	return ""
}

func shot() string {
	time.Sleep(450 * time.Millisecond)
	img, err := screenshot()
	if err != nil {
		return "Error: " + err.Error()
	}
	return "IMG:" + img
}

func atoi(s string, def int) int {
	n, err := strconv.Atoi(strings.TrimSpace(s))
	if err != nil {
		f, err2 := strconv.ParseFloat(strings.TrimSpace(s), 64)
		if err2 != nil {
			return def
		}
		return int(f)
	}
	return n
}

func runGame(name string, in M) (string, bool) {
	s := func(k string) string { v, _ := in[k].(string); return v }
	switch name {
	case "play_game":
		mins := atoi(s("minutes"), 5)
		if mins < 1 {
			mins = 1
		}
		if mins > 30 {
			mins = 30
		}
		goal := clip(s("goal"), 300)
		if !confirm(fmt.Sprintf("Let Jarvis play for up to %d minutes?\n\nGoal: %s\n\nIt will use your mouse and keyboard. To stop: click Stop in Jarvis or move the mouse to the top-left corner of the screen.\n\nNote: some games with anti-cheat ban automated input. Only use this in games where that is allowed.", mins, goal)) {
			return "The user said no.", true
		}
		gameMu.Lock()
		gameStop, gameGoal = false, goal
		gameUntil = time.Now().Add(time.Duration(mins) * time.Minute)
		gameMu.Unlock()
		tainted = true
		gamePlayed = true
		return fmt.Sprintf("Game control is on for %d minutes. Call game_screen to see the game, then act with game_click, game_key, game_look, game_scroll and game_wait. Each returns a new screenshot. Be patient: act, look, think. If the Jarvis window is in front, click the game window first. When the goal is reached or time runs out, call stop_game and say what happened. Goal: %s", mins, goal), true
	case "stop_game":
		stopGame()
		return "Stopped. The controls are back with the user.", true
	case "game_screen":
		if g := guard(); g != "" {
			return g, true
		}
		return shot(), true
	case "game_click":
		if g := guard(); g != "" {
			return g, true
		}
		sc := float64(screenW()) / 1280.0
		x, y := int(float64(atoi(s("x"), 0))*sc), int(float64(atoi(s("y"), 0))*sc)
		pSetCursorPos.Call(uintptr(x), uintptr(y))
		time.Sleep(60 * time.Millisecond)
		down, up := uintptr(0x2), uintptr(0x4)
		if strings.HasPrefix(strings.ToLower(s("button")), "r") {
			down, up = 0x8, 0x10
		}
		n := atoi(s("clicks"), 1)
		if n < 1 || n > 2 {
			n = 1
		}
		for i := 0; i < n; i++ {
			pMouseEvent.Call(down, 0, 0, 0, 0)
			time.Sleep(40 * time.Millisecond)
			pMouseEvent.Call(up, 0, 0, 0, 0)
			time.Sleep(80 * time.Millisecond)
		}
		return shot(), true
	case "game_key":
		if g := guard(); g != "" {
			return g, true
		}
		if strings.Contains(strings.ToLower(foregroundTitle()), "jarvis") {
			return "The Jarvis window is in front, so keys would go to Jarvis. Click the game window first.", true
		}
		var vks []uint16
		for _, k := range strings.Split(s("keys"), "+") {
			vk, ok := vkOf(k)
			if !ok {
				return "I don't know the key \"" + k + "\".", true
			}
			vks = append(vks, vk)
		}
		if len(vks) == 0 || len(vks) > 4 {
			return "Give one to four keys joined with +.", true
		}
		hold := atoi(s("hold_ms"), 0)
		if hold < 40 {
			hold = 40
		}
		if hold > 5000 {
			hold = 5000
		}
		for _, v := range vks {
			sendKey(v, false)
			time.Sleep(15 * time.Millisecond)
		}
		time.Sleep(time.Duration(hold) * time.Millisecond)
		for i := len(vks) - 1; i >= 0; i-- {
			sendKey(vks[i], true)
		}
		return shot(), true
	case "game_look":
		if g := guard(); g != "" {
			return g, true
		}
		dx, dy := atoi(s("dx"), 0), atoi(s("dy"), 0)
		for _, v := range []*int{&dx, &dy} {
			if *v > 1500 {
				*v = 1500
			}
			if *v < -1500 {
				*v = -1500
			}
		}
		// move in small steps so games that read mouse deltas notice it
		steps := 10
		for i := 0; i < steps; i++ {
			pMouseEvent.Call(0x1, uintptr(int32(dx/steps)), uintptr(int32(dy/steps)), 0, 0)
			time.Sleep(12 * time.Millisecond)
		}
		return shot(), true
	case "game_scroll":
		if g := guard(); g != "" {
			return g, true
		}
		n := atoi(s("amount"), 0)
		if n > 20 {
			n = 20
		}
		if n < -20 {
			n = -20
		}
		pMouseEvent.Call(0x800, 0, 0, uintptr(int32(n*120)), 0)
		return shot(), true
	case "game_wait":
		if g := guard(); g != "" {
			return g, true
		}
		ms := atoi(s("ms"), 1000)
		if ms > 5000 {
			ms = 5000
		}
		if ms > 0 {
			time.Sleep(time.Duration(ms) * time.Millisecond)
		}
		return shot(), true
	}
	return "", false
}

// pruneImages keeps only the newest screenshots in the conversation so a long game doesn't blow the token limit.
func pruneImages(keep int) {
	type ref struct {
		set func()
	}
	var refs []ref
	for _, m := range msgs {
		mm, ok := m.(M)
		if !ok {
			continue
		}
		switch c := mm["content"].(type) {
		case []any: // OpenAI user messages with image parts, and Anthropic tool_result lists
			for i, p := range c {
				part, ok := p.(M)
				if !ok {
					continue
				}
				if part["type"] == "image_url" {
					idx, cc := i, c
					refs = append(refs, ref{func() { cc[idx] = M{"type": "text", "text": "[older screenshot removed]"} }})
				} else if part["type"] == "tool_result" {
					if inner, ok := part["content"].([]M); ok {
						pp := part
						_ = inner
						refs = append(refs, ref{func() { pp["content"] = "[older screenshot removed]" }})
					}
				}
			}
		}
	}
	for i := 0; i < len(refs)-keep; i++ {
		refs[i].set()
	}
}
