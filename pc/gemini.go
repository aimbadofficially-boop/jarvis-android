package main

import (
	"encoding/base64"
	"encoding/json"
	"fmt"
	"strings"
)

// geminiAudio finds the first base64 audio payload anywhere in a Gemini answer.
func geminiAudio(v any) []byte {
	switch x := v.(type) {
	case map[string]any:
		if d, _ := x["data"].(string); len(d) > 200 {
			t, _ := x["type"].(string)
			mt, _ := x["mime_type"].(string)
			if t == "audio" || strings.HasPrefix(mt, "audio") {
				if b, err := base64.StdEncoding.DecodeString(d); err == nil {
					return b
				}
			}
		}
		for _, c := range x {
			if b := geminiAudio(c); b != nil {
				return b
			}
		}
	case []any:
		for _, c := range x {
			if b := geminiAudio(c); b != nil {
				return b
			}
		}
	}
	return nil
}

// geminiSpeak turns text into a WAV with Gemini text-to-speech.
func geminiSpeak(key, voice, text string) ([]byte, error) {
	if voice == "" {
		voice = "Charon"
	}
	body := M{
		"model":             "gemini-3.8-flash-tts",
		"input":             []M{{"type": "user_input", "content": []M{{"type": "text", "text": text}}}},
		"response_format":   M{"type": "audio"},
		"generation_config": M{"speech_config": []M{{"voice": voice}}},
	}
	r, err := api("https://generativelanguage.googleapis.com/v1beta/interactions", map[string]string{"x-goog-api-key": key}, body)
	if err != nil {
		return nil, err
	}
	b := geminiAudio(any(map[string]any(r)))
	if b == nil {
		j, _ := json.Marshal(r)
		return nil, fmt.Errorf("Gemini sent no audio (%d bytes)", len(j))
	}
	return b, nil
}
