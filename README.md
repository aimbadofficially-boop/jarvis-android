# Jarvis for Android

A voice assistant that can control your phone. Claude is the brain, and replies are spoken in a British butler-style voice.

## Get the app
1. Push to `main` (or run the **Build APK** workflow in the Actions tab).
2. When it finishes, open the **Releases** page of this repo on your phone and download `app-debug.apk`.
3. Open it and allow "install unknown apps" for your browser when asked.

## Set it up
1. Open Jarvis, tap **Settings**, and paste an Anthropic API key (console.anthropic.com), or use a free Groq key (console.groq.com): tap "Use Groq", paste the key, and tick "Use this provider instead of Anthropic". Any OpenAI-style provider works by changing the provider address and model.
2. Optional: paste a Fish Audio API key for the Jarvis voice (free models work) and for voice recognition. Without it, the phone's own voice is used. Use "Find a voice" in Settings to pick another.
3. Tap **Permissions** and allow the ones you want (microphone, calls, texts, contacts).
4. Tap **Screen control** and turn Jarvis on under Accessibility. This lets it read the screen and tap, type and scroll.

## More access
- **Notifications and reminders**: Jarvis can post notifications to you and set reminders.
- **Wi-Fi devices**: Jarvis can scan your network, send HTTP requests to devices (smart plugs, lights, Home Assistant and similar) and wake computers with Wake-on-LAN. It asks before every request.
- **Web**: Jarvis can search the web and read pages (it won't open local network addresses).
- **Calls and texts**: Jarvis can call and text your contacts after you confirm each one.
- **Notification access** lets Jarvis read your notifications. Turn on "Read new notifications aloud" in Settings to hear them in background mode.
- **Files access** lets Jarvis list, search and read text files in shared storage. It can also write, move and delete files, and asks you before each change. Deletes are permanent. It won't touch the top level of storage or the Android app data folder.
- **Gmail**: add your address and a Google app password in Settings. Jarvis can list, read and send mail over IMAP/SMTP. Sending always asks you first.
- Email, notification and file text is sent to your AI provider when you ask about it.
- On a sideloaded app, Android may say "Restricted setting" for Notification access and Screen control. Allow it under App info, then the three-dot menu.

## Memory and more
- Jarvis remembers things you tell it. Open **Memory** to see or clear them.
- It can swipe, tap, auto-scroll and control music or video.
- Everything said in background mode, including Jarvis's replies, shows up in the app's chat.

## Hands-free
Tap **Hands-free** and Jarvis keeps listening while the app is open, answering each thing you say with no wake word needed.

## Background mode
Tap **Background mode** to keep Jarvis listening with the app closed or the screen off. Say "Jarvis" followed by a request, or just "Jarvis" and wait for "Yes, boss?". A notification with a Stop button shows while it runs. Allow the battery exemption when asked, or Android may stop it. Your phone's speech recognizer may beep each time it starts listening.

## Notes
- Calls and texts always ask you to confirm on screen first.
- Keys are stored on the phone in the app's private storage.
- Android only lets an app start other apps while it is on screen, so multi-step jobs inside other apps rely on Screen control.
- Debug build, not on the Play Store.


## More features
- **Floating button:** turn it on in Settings (needs Screen control). Tap the J bubble from any app to talk to Jarvis without the wake word. Drag it where you like.
- **Share to Jarvis:** use Android's Share menu in any app and pick Jarvis to send him a link, text or picture.
- **Camera:** tap Camera to take a photo; type a question first if you like.
- **Routines:** say "save a routine called good night that sets my volume to 10 and sets an alarm for 7". Later, say "run good night".
- **Passcode:** set one in Settings. Calls, texts, emails, file changes and device actions then need it after you say yes.
- **Smart home:** add your Home Assistant address and token in Settings, or ask Jarvis to save a plug by its web addresses.
- **Clap mode:** tap Clap mode, then clap twice and Jarvis answers "Yes, boss?" and listens. It replaces the wake word while it's on, since only one can use the microphone at a time.
- **Morning briefing:** set a time in Settings (24-hour, like 07:30). Jarvis wakes up and tells you the date, your calendar, important emails and the weather. A small alarm icon shows while it's scheduled.
- **Calendar:** "what's on tomorrow?", "book dentist Friday at 3", "move my 2pm to 4". Tap Permissions to allow calendar access.
- **Live interpreter:** "interpret into Spanish". Everything you say is translated and spoken. Say "stop translating" to end it. A Fish Audio voice sounds better for other languages.
- **Driving mode:** shorter answers, new messages read aloud, and navigation by voice.
- **Focus and sleep modes:** Do Not Disturb (alarms still ring), brightness, volume, alarm and calming sounds. Android will ask you to allow Do Not Disturb and brightness changes the first time.
- **Take control:** for big jobs like "find me a pizza place and start the booking". He confirms first, works step by step, and stops before anything is bought or sent. Tap Stop or the floating button to halt him.
- **Activity log:** "what did you do?" or tap Activity log to see every action he took.
- **Orb and widget:** the app shows a glowing orb that pulses as Jarvis listens, thinks and speaks. Add the Jarvis widget to your home screen for a one-tap talk button.
- **Calls:** in background mode he announces who is calling. Say "Jarvis answer" or "Jarvis decline".
- **WhatsApp:** "message Mom on WhatsApp that I'm late" (contacts need a country code, like +63).
- **Photos and PDFs:** "find the photo of my dog at the beach", "read page 2 of that PDF in Downloads".
- **Screen help:** long-press the floating button and Jarvis looks at your screen and offers help.
- **Updates:** add a read-only GitHub token in Settings and the app will offer new builds from your Releases page.
- **Backup:** Backup / restore saves your settings, memory, routines and devices to a file.
- **Offline:** with no internet he still does timers, alarms, flashlight, volume, music controls, the time, battery and opening apps.
- **Signing:** builds are now signed with a fixed key, so updates install over each other. The first build after this change needs the old one uninstalled first.

## Listening, voice lock, social apps, web
- **Listening** (one toggle) wakes to "Jarvis" and/or a double clap. Say "only wake to claps" / "only wake to your name" / "both" to choose.
- **Voice recognition:** say "activate voice recognition" and Jarvis learns your voice, then ignores other voices. Say "turn off voice recognition" to stop. It is a basic voiceprint, not a security lock, and needs a Fish Audio key.
- **Social apps:** ask Jarvis to open Instagram, TikTok, etc., scroll, like or search. Anything that posts or sends is confirmed first.
- **Web:** web search, page reading, weather and news.

## Jarvis PC app
`pc/` is the Windows app (Go). GitHub builds `Jarvis.exe` with the APK and attaches it to each release. It shows a pairing code; tell the phone "pair my computer" and the code. There is no Wi-Fi search or Bluetooth. Commands go directly to the PC when it is reachable (same Wi-Fi or USB tethering) and otherwise through the free ntfy.sh relay, encrypted and signed with the code, so it works with no Wi-Fi.

## More things Jarvis can do

- **Block apps and websites.** Say "block TikTok", "block tiktok.com", "block Instagram for 2 hours", "allow YouTube 30 minutes a day" or "block games from 9 pm to 6 am". Needs Screen control. Unblocking needs your confirmation and passcode, can be made to wait (`set_unblock_delay`), and a "lock in" can't be undone until its time is up. You can still switch Screen control off in Android settings, so ask a friend to hold the passcode if willpower is the problem.
- **Instant commands.** Timers, flashlight, volume, music buttons, the time and battery, "open <app>", "I spent 200 on food" and saved routines run on the phone with no AI call, so they are instant and work offline.
- **Stop him while he talks.** Say "stop" or "quiet" while Jarvis is speaking (listening mode).
- **Smart replies.** "Any messages?" then pick a reply; he sends it from the notification after you confirm.
- **Spending tracker**, **evening summary** (`evening_summary`), **battery saver**, **focus mode** and a **daily Do Not Disturb schedule**.
- **Find my phone / PC.** The PC app has a "Find my phone" button; say "find my computer" on the phone. Needs the PC paired.
- **Photo questions.** "What is this?" opens the camera and answers about the picture.
- **Widget.** Talk button, torch and quiet buttons, and your next reminders.
- Menu, Download memory & routines saves a readable text file (memory, routines and spending).

## Gemini and Maps
- Free AI: in Settings tap "Use Gemini (free)" and paste a key from aistudio.google.com. Tick "Use Gemini for the Jarvis voice" to also use Gemini for speaking and for understanding speech (falls back to the phone voice if it fails).
- Location: Jarvis can say where you are (`where_am_i`), search Google Maps (`maps_search`), show directions (`maps_directions`), start navigation (`maps_navigate`) and share your location link (`share_location`, you choose the recipient). Allow Location when asked.
- Several Gmail accounts: add extras in Settings (one per line, address then app password). Ask Jarvis to check "all" accounts or send from a particular one.
- Settings has three AI choices: Anthropic, FastRouter (own key and model) and any other OpenAI-style key (Gemini, Groq, OpenRouter...). Pick which one Jarvis uses at the top.
- Easier pairing: the PC app shows a QR code (and a Copy code button). Scan it with the phone camera, or use Menu, Pair with computer, then paste. Rule: every phone update is mirrored in pc/.
- PC app now matches the phone: three AI choices (Anthropic, FastRouter, any other key) and optional Gemini voice.
- PC app also has Gmail (several accounts), spending, saved routines, evening summary, program blocker and Google Maps links.
- PC: opening a newer Jarvis.exe now closes an older one that is still running in the background and takes over.
- PC: Jarvis can play games: say 'play <game> for 10 minutes, do X'. It sees the screen and uses mouse and keyboard, with a Stop game button and a mouse-to-top-left-corner emergency stop. Don't use it in games with anti-cheat.
- Voice is more live: the phone starts speaking the first sentence while the AI is still writing (streaming, turn off with pref live_speech); the PC voice plays the first sentence while the rest is prepared.
- Import memories and routines: phone Menu, Import memory & routines (adds to what you have); PC Settings, Import. Works with the downloaded text file or a backup.
- Music: play_music now asks for exact title, artist, kind and app, checks what actually started (now_playing) and retries with a search and tap if it's the wrong track. Spotify Free can't always choose a specific track; YouTube Music and YouTube can.
- Voice never makes you wait on a slow online voice: after about 3 seconds that sentence is spoken with the phone/Windows voice instead. A new message on the PC cuts off the old speech.
