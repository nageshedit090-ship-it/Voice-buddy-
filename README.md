# Voice Buddy

Tap-to-talk voice assistant for Android (Hindi, Marathi, English).

## Build the APK
1. Create a new GitHub repo and upload everything in this folder (keep the `.github` folder).
2. Open the **Actions** tab, run **Build APK** (it also runs on every push).
3. When it finishes, open the run and download the **VoiceBuddy-apk** artifact. Unzip and install `app-debug.apk`.

## First run
Allow the microphone, open Settings, paste your Anthropic API key, then tap the orb.

## Offline commands (work without internet)
- Open app: "open YouTube", "यूट्यूब उघड", "यूट्यूब खोलो"
- Alarm: "alarm at 7 am", "सकाळी 7 वाजता अलार्म", "सुबह 6:30 बजे अलार्म"
- Call: "call Mom", "आईला फोन कर", "मम्मी को फोन करो" (opens the dialer with the number; allow contacts permission once)
- Torch: "torch on", "टॉर्च बंद कर"
- Time: "what time is it", "किती वाजले", "कितने बजे हैं"
Everything else goes to Claude and needs internet.

## WhatsApp and music (need internet / the apps installed)
- WhatsApp: "send WhatsApp to Mom saying I will be late", "आईला व्हॉट्सअ‍ॅप कर की मी येतो", "मम्मी को मैसेज भेजो मैं देर से आऊंगा". It opens the chat with the message filled in; you tap send.
- Music: "play Kesariya", "play Kesariya on YouTube", "यूट्यूब वर अरिजित सिंह गाणी लाव", "तुम हि आना बजाओ".

## Hands-free (wake word)
1. Make a free account at console.picovoice.ai and copy your AccessKey.
2. In the app: Settings, paste the key under "Picovoice key", Save.
3. Turn on "Hands-free". Say "Jarvis", hear a beep, then speak your command.
Works while the app is open and the screen is on (the screen stays awake in this mode).

Custom wake word (optional): in the Picovoice console train "Hey Buddy" for Android, download the .ppn file, rename it `buddy.ppn` and put it in `app/src/main/assets/` before building.
