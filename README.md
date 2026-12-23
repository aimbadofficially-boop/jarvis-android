# Jarvis for Android

A voice assistant that can control your phone. Claude is the brain, and replies are spoken in a British butler-style voice.

## Get the app
1. Push to `main` (or run the **Build APK** workflow in the Actions tab).
2. When it finishes, open the **Releases** page of this repo on your phone and download `app-debug.apk`.
3. Open it and allow "install unknown apps" for your browser when asked.

## Set it up
1. Open Jarvis, tap **Settings**, and paste an Anthropic API key (console.anthropic.com), or an OpenRouter key (openrouter.ai) and tick "Use OpenRouter instead of Anthropic". For OpenRouter the model defaults to `openrouter/free`, which lets OpenRouter pick a free model. You can type a specific model id instead.
2. Optional: paste an ElevenLabs API key for the nicer voice. Without it, the phone's own British voice is used.
3. Tap **Permissions** and allow the ones you want (microphone, calls, texts, contacts).
4. Tap **Screen control** and turn Jarvis on under Accessibility. This lets it read the screen and tap, type and scroll.

## Notes
- Calls and texts always ask you to confirm on screen first.
- Keys are stored on the phone in the app's private storage.
- Android only lets an app start other apps while it is on screen, so multi-step jobs inside other apps rely on Screen control.
- Debug build, not on the Play Store.
