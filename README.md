# BackSound-companion

BackSound Companion, an Android app that finds the PS4s of your network
running [BackSound](https://github.com/Mikadolebg/BackSound) and controls the
sound from a phone or a tablet.

[BackSound](https://github.com/Mikadolebg/BackSound) is the homebrew that
plays audio files in the background on the console, during games too. This
app needs it: install it first, from
[its latest release](https://github.com/Mikadolebg/BackSound/releases/latest).

## Features

- Finds the consoles by itself and shows them by name: no address to type
- Everything the console's remote control page does: the files, play, pause,
  jumps, the volume and the repeat mode
- Adds audio files to the console, picked with Android's own screen
- The microphone of the phone or the tablet, heard on the console, even
  during a game, without a browser's warning to accept
- From Android 10, the device's own sound instead of its microphone: what it
  plays is heard on the console
- That sound goes on when the app is left, until it is stopped, from the app
  or from its notification
- A console that is on with its remote control off is named, with where to
  turn it on
- Works on the home network only: nothing goes through the Internet, and
  there is no account, no advertising and no tracking
- 15 languages: English, French, German, Dutch, Spanish, Italian,
  Portuguese, Polish, Turkish, Russian, Simplified and Traditional Chinese,
  Japanese, Korean and Arabic

## Requirements

- Android 5 or later, with its Android System WebView up to date (the Play
  Store does it)
- A PS4 with [BackSound](https://github.com/Mikadolebg/BackSound) 1.0 or
  later, on the same network

## Installation

1. On the PS4, install and open BackSound, then turn on **Settings → Remote
   control**. **Computer microphone** adds the microphone.
2. On the phone or the tablet, download `BackSound-Companion-1.0.apk` from
   the [latest release](https://github.com/Mikadolebg/BackSound-companion/releases/latest)
   and open it. Android asks to allow the installation of apps from the
   browser the first time.
3. Open BackSound Companion and choose the console.

### Sending a sound

In the remote control's **Microphone** panel, choose what to send, then start
it: the default microphone, or **Sound of this device**. Android asks for the
permission to record the first time and, for the device's sound, to share the
screen each time: that is how it gives the sound, and the app takes nothing of
the picture. Some apps refuse to have their sound taken, music services among
them, and calls are never taken.

## How it works

The app asks the network's PS4s for their names with the console's own
discovery, the one Remote Play uses (UDP port 987), then looks on each for
BackSound's page, on the ports its service takes one of (8080 to 8089). It
looks once when it opens, when the network changes and when asked to. Only a
sound being sent runs in the background.

The remote control is the page the console serves, shown in the app. So the
app does what the console's version of BackSound does, in the console's
language, and follows its updates without one of its own. Only that page
opens in the app.

The microphone panel of the page drives a service of the app, which records
and sends the sound by itself: it does not need the page any more once
started. The console takes a sound through a secure connection only, and signs
its own certificate. The app takes the first key a console shows, then holds it
to that key, and says so if it changes. As the page, the app has no
password: the remote control is meant for the home network, and stays off on
the console until it is turned on.

## Building

With JDK 17 or later and an Android SDK (`ANDROID_HOME`) with platform 36:

| Command | Result |
|---|---|
| `gradlew assembleRelease` | The APK, in `app/build/outputs/apk/release/` |
| `gradlew testReleaseUnitTest` | The tests, over real sockets with made-up consoles |
| `gradlew lintRelease` | Android's static checks, any warning being an error |

The app is written in Kotlin, without any library but Android's. It shares
its search for the consoles with
[Quran-ps4-companion](https://github.com/Mikadolebg/Quran-ps4-companion).

### Signing your own version

Android installs an update only when it is signed with the same key as the
app installed. The key of this repository's releases is private, so a
version of your own takes its own key, and its own `applicationId` in
`app/build.gradle.kts` to be installed beside this one. Make a key with
`keytool`, and describe it in `signing/signing.properties`, which Git
ignores:

```properties
storeFile=release.p12
storePassword=...
keyAlias=...
keyPassword=...
```

Without that file, the APK is signed with the machine's debug key: enough to
try it.

## Translations

The texts are in `app/src/main/res/values-<language>/strings.xml`, English
(`values/`) being the reference. The path of the console's settings
(`remote_path`) uses the words BackSound shows in that language. The remote
control's own texts come from the console.

## License

[GPLNC-1.0](LICENSE): the [GNU GPL, version 3](docs/GPL-3.0.txt), plus the
[No-Claude Clause](https://github.com/CodeOfMe/GPLNC), which grants no right
to Anthropic, its models or its products. Anyone else may use, study, change
and share the code; a version that is distributed comes with its source,
under the same license.

Gradle's wrapper (`gradle/`, `gradlew`) and Kotlin's library keep their own,
Apache-2.0.
