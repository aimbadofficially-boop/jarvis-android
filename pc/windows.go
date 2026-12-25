package main

import (
	"fmt"
	"io/fs"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"syscall"
	"time"
	"unsafe"
)

var user32 = syscall.NewLazyDLL("user32.dll")
var shell32 = syscall.NewLazyDLL("shell32.dll")

func wide(s string) uintptr {
	p, _ := syscall.UTF16PtrFromString(strings.ReplaceAll(s, "\x00", ""))
	return uintptr(unsafe.Pointer(p))
}

func shellOpen(target string) {
	shell32.NewProc("ShellExecuteW").Call(0, wide("open"), wide(target), 0, 0, 1)
}

// findMe makes this computer beep loudly for a few seconds, so the phone can help you find it.
func findMe() {
	beep := syscall.NewLazyDLL("kernel32.dll").NewProc("Beep")
	go user32.NewProc("MessageBoxW").Call(0, wide("Jarvis: here I am!"), wide("Jarvis"), 0x40|0x40000)
	for i := 0; i < 8; i++ {
		beep.Call(1200, 350)
		time.Sleep(150 * time.Millisecond)
		beep.Call(900, 350)
		time.Sleep(250 * time.Millisecond)
	}
}

// ensureFirewall lets the phone reach this app over USB tethering or Wi-Fi. Windows blocks it otherwise, which looks
// to the phone like "can't find the computer". It asks for permission (the Windows admin prompt) at most 3 times.
func ensureFirewall() {
	const name = "Jarvis phone link"
	c := exec.Command("netsh", "advfirewall", "firewall", "show", "rule", "name="+name)
	c.SysProcAttr = &syscall.SysProcAttr{HideWindow: true}
	if out, err := c.CombinedOutput(); err == nil && strings.Contains(string(out), name) {
		return
	}
	home, _ := os.UserHomeDir()
	marker := filepath.Join(home, ".jarvis_fw")
	n := 0
	if b, err := os.ReadFile(marker); err == nil {
		n = len(b)
	}
	if n >= 3 {
		return
	}
	os.WriteFile(marker, []byte(strings.Repeat("x", n+1)), 0600)
	args := `advfirewall firewall add rule name="` + name + `" dir=in action=allow protocol=TCP localport=8765 profile=any`
	shell32.NewProc("ShellExecuteW").Call(0, wide("runas"), wide("netsh"), wide(args), 0, 0)
}

func confirm(msg string) bool {
	// Yes/No, question icon, default No, always on top
	r, _, _ := user32.NewProc("MessageBoxW").Call(0, wide(msg), wide("Jarvis"), 0x4|0x20|0x100|0x40000)
	return r == 6
}

func control(a string) error {
	keys := map[string]uintptr{"play_pause": 0xB3, "next": 0xB0, "previous": 0xB1, "volume_up": 0xAF, "volume_down": 0xAE, "mute": 0xAD}
	if k, ok := keys[a]; ok {
		p := user32.NewProc("keybd_event")
		p.Call(k, 0, 1, 0)
		p.Call(k, 0, 3, 0)
		return nil
	}
	cmds := map[string][]string{
		"lock":     {"rundll32.exe", "user32.dll,LockWorkStation"},
		"sleep":    {"rundll32.exe", "powrprof.dll,SetSuspendState", "0,1,0"},
		"shutdown": {"shutdown", "/s", "/t", "10"},
		"restart":  {"shutdown", "/r", "/t", "10"},
	}
	c, ok := cmds[a]
	if !ok {
		return fmt.Errorf("unknown action")
	}
	time.AfterFunc(time.Second, func() { exec.Command(c[0], c[1:]...).Run() })
	return nil
}

func openApp(name string) error {
	n := strings.ToLower(strings.TrimSpace(name))
	built := map[string]string{"notepad": "notepad.exe", "calculator": "calc.exe", "paint": "mspaint.exe", "explorer": "explorer.exe", "settings": "ms-settings:"}
	if t, ok := built[n]; ok {
		shellOpen(t)
		return nil
	}
	best := ""
	for _, root := range []string{os.Getenv("APPDATA"), os.Getenv("ProgramData")} {
		filepath.WalkDir(filepath.Join(root, `Microsoft\Windows\Start Menu\Programs`), func(p string, d fs.DirEntry, err error) error {
			if err != nil || d.IsDir() || !strings.EqualFold(filepath.Ext(p), ".lnk") {
				return nil
			}
			base := strings.ToLower(strings.TrimSuffix(d.Name(), filepath.Ext(p)))
			if n != "" && !strings.Contains(base, "uninstall") && (base == n || (best == "" && strings.Contains(base, n))) {
				best = p
			}
			return nil
		})
	}
	if best == "" {
		return fmt.Errorf("no app called %q in the Start menu", name)
	}
	shellOpen(best)
	return nil
}

func ps(script string, env ...string) (string, error) {
	c := exec.Command("powershell", "-NoProfile", "-NonInteractive", "-Command", script)
	c.SysProcAttr = &syscall.SysProcAttr{HideWindow: true}
	c.Env = append(os.Environ(), env...)
	out, err := c.Output()
	return strings.TrimSpace(string(out)), err
}

func screenshot() (string, error) {
	return ps(`Add-Type -AssemblyName System.Windows.Forms,System.Drawing
$r=[Windows.Forms.Screen]::PrimaryScreen.Bounds
$b=New-Object Drawing.Bitmap $r.Width,$r.Height
[Drawing.Graphics]::FromImage($b).CopyFromScreen($r.Location,[Drawing.Point]::Empty,$r.Size)
$s=New-Object Drawing.Bitmap $b,1280,([int](1280*$r.Height/$r.Width))
$m=New-Object IO.MemoryStream
$s.Save($m,[Drawing.Imaging.ImageFormat]::Jpeg)
[Convert]::ToBase64String($m.ToArray())`)
}

func typeText(t string) error {
	// text goes through an environment variable so it is never run as script
	_, err := ps(`Add-Type -AssemblyName System.Windows.Forms
(New-Object -ComObject Shell.Application).MinimizeAll()
Start-Sleep 4
$t=$env:JTEXT -replace '([+^%~(){}\[\]])','{$1}'
[Windows.Forms.SendKeys]::SendWait($t)`, "JTEXT="+t)
	return err
}

func openWindow(link string) {
	for _, root := range []string{os.Getenv("ProgramFiles(x86)"), os.Getenv("ProgramFiles"), os.Getenv("LOCALAPPDATA")} {
		for _, p := range []string{`Microsoft\Edge\Application\msedge.exe`, `Google\Chrome\Application\chrome.exe`} {
			full := filepath.Join(root, p)
			if _, err := os.Stat(full); err == nil && exec.Command(full, "--app="+link, "--window-size=420,760", "--autoplay-policy=no-user-gesture-required").Start() == nil {
				return
			}
		}
	}
	shellOpen(link)
}
