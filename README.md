# Zer0 Voice 🎙️

An offline, hands-free voice-controlled Android assistant built with **Kotlin**, **Vosk Speech Recognition**, and **Android Accessibility Services**. Zer0 Voice runs completely locally on your device without requiring an internet connection, featuring a two-step wake-word flow (`"Hey Zero"`), screen wake/unlock gestures, and voice-activated app launching.

---

## ✨ Features

- **100% Offline Speech Recognition:** Powered by [Vosk](https://alphacephei.com/vosk/), processing all audio locally on the device.
- **Two-Step Wake-Word Detection:** Say **"Hey Zero"** to wake the assistant, followed by your command within an 8-second active window.
- **Hands-Free Device Control:** Uses Android Accessibility Services and WakeLocks to wake the screen, perform swipe-up unlock gestures, and launch apps.
- **Background Foreground Service:** Runs reliably in the background with persistent notification status updates.

---

## 🛠️ Tech Stack

- **Language:** Kotlin
- **Minimum SDK:** Android 8.0 (API 26)
- **Target / Compile SDK:** API 37
- **Speech-to-Text Engine:** `com.alphacephei:vosk-android:0.3.47` & `net.java.dev.jna:jna:5.14.0`
- **Core Android APIs:** `AccessibilityService`, `ForegroundService` (`microphone`), `PowerManager.WakeLock`

---

## 🗣️ Supported Voice Commands

1. **Wake the Assistant:**
   - `"Hey Zero"`
2. **Execute a Command (within 8 seconds of waking):**
   - `"Unlock phone"` / `"Open lock"` — Wakes the screen and performs an unlock swipe gesture.
   - `"Open YouTube"` — Launches YouTube.
   - `"Open WhatsApp"` — Launches WhatsApp.
   - `"Open Camera"` — Launches the Camera app.

---

## 🚀 Getting Started

### Prerequisites
- **Android Studio** (Ladybug / Meerkat or newer recommended)
- **JDK 11+**
- An Android device (API 26+) or Emulator with microphone support

### Setup & Installation

1. **Clone the repository:**
   ```bash
   git clone [https://github.com/kaveeshakalhara04/Zero_mobile_voice_controler.git](https://github.com/kaveeshakalhara04/Zero_mobile_voice_controler.git)
   cd Zero_mobile_voice_controler
