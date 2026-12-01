# Phone calls and microphones

[Watch the microphones, calls and vehicle Audio walkthrough](settings-walkthroughs.md#audio-and-calls).

## Choose the call path

- **Android Auto, USB or wireless:** pair the Android phone with the car and keep Bluetooth **Phone calls ON**. Calls use native Bluetooth hands-free audio and the car microphone. USB projection does not replace this call path.
- **CarPlay, recommended USB:** leave the iPhone **unpaired from car Bluetooth**. Calls and button-initiated Siri use the car microphone through CarPlay. Complete the one-time setup below for native call display and steering-wheel controls on supported vehicles.
- **Paired wireless CarPlay:** use **Car Bluetooth** for calls and leave **CarPlay audio** selected for music, navigation and Siri. Pairing alone does not determine the media route.

Select **OpenAutoLink** in vehicle **Audio** for projected music/navigation. Media-source selection does not change the call path. See [phone media playback](../README.md#play-phone-media-from-vehicle-audio).

## Android Auto — USB and wireless

1. Follow [USB setup](../README.md#usb) or [wireless WPP setup](wireless-wpp.md). Neither needs a separate OpenAutoLink phone app.
2. Pair the phone with the car and keep Bluetooth **Phone calls ON**. Wireless also needs this profile for startup. Disable Bluetooth **Media audio** if it competes with projected music.
3. Open **Settings → Audio → Android Auto**. Leave **Assistant microphone → Car** for the car microphone, or choose **Phone** for assistant input from the phone. This choice does not affect calls or CarPlay.

Audio choices save automatically. The assistant choice applies to the next microphone stream; **Android Auto · Volume offsets** (**Media**, **Navigation**, **Assistant / Speech**) apply to the next Android Auto connection. Their default is 0, and they do not adjust CarPlay.

## CarPlay — recommended unpaired USB

1. Install OAL with your own [authorized authentication files](carplay-private-mfi-assets.md), open **Settings → Connection**, choose **CarPlay** or **Both** under **Phones**, and use a data cable (choose **USB only** if wireless should be disabled for both phone types), and tap **Save changes**. If already connected, unplug and reconnect to apply connection changes.
2. **Unpair the iPhone from the car and leave Bluetooth disconnected.** Connect a data-capable cable. [Approve both GM USB prompts each time](../README.md#gm-usb-prompts--android-auto-and-carplay), OAL’s separate local VPN consent when requested, and any iPhone **Trust** prompt. USB needs no car Wi-Fi setup.
3. Select **OpenAutoLink** in vehicle **Audio** for music/navigation.
4. In **Settings → Audio → CarPlay → CarPlay calls**, leave **Call handling → CarPlay** (Recommended) and **Extra car ringtone → Off**.
5. Tap **Set up calls**, allow Android’s phone permission, enable **OpenAutoLink** in **Calling accounts**, and return to OAL. **Setup → Ready** updates automatically. If permission was already granted, the action may read **Continue to calling accounts** instead.
6. Allow microphone access for calls and Siri. Under **Audio → CarPlay**, use **Enable microphone** if shown. If OAL asks to reconnect afterward, reconnect USB when not in a call.

**CarPlay calls:** Incoming calls support the car’s native call display and steering-wheel controls. Outgoing calls currently don’t appear there because of limitations in the Android Automotive integration available to OpenAutoLink. Use the CarPlay screen to control outgoing calls; call audio and the cabin microphone still work.

Call setup is needed once, not on every reconnect. An approved older OAL account remains usable. Your handler and ringtone choices are saved automatically; there is no Save, Inspect, Arm or Apply step for normal calls/Siri. A handler change during a call applies to the next call and leaves the current call running.

<img src="screenshots/GM-Calling-Accounts-Redacted.jpg" alt="GM Calling accounts with separate Bluetooth and OAL switches" width="900">

*Turn on the OAL account, then return to OAL. Its current name is OpenAutoLink.*

### Alternative — Car Bluetooth calls

If you need to keep the iPhone paired:

1. In **Settings → Audio → CarPlay → CarPlay calls**, select **Call handling → Car Bluetooth**.
2. Pair the iPhone with the vehicle and keep **Phone calls ON / Media audio OFF**.
3. If the vehicle has not applied the change, reconnect the pairing from the car’s Bluetooth settings. On the car hotspot, leave **Settings → Audio → CarPlay → Car hotspot audio → CarPlay audio** selected. Keep **OpenAutoLink** selected in vehicle Audio for music/navigation.

In this mode, the car’s Bluetooth system handles calls; OAL does not add its own native-call presentation or controls. OAL calling-account approval is not needed. CarPlay Siri still uses the car microphone. The handler selector does not change Bluetooth profiles or the iPhone’s audio destination for you.

GM may restore Media audio after a wake; recheck it if playback changes. If music pauses repeatedly, see [audio troubleshooting](troubleshooting.md#carplay-keeps-pausing). Do not use Bluetooth and OAL as simultaneous native call providers or expect automatic call-provider handover when another phone connects.

## Audio settings

**Car hotspot audio** is independent of **Call handling**. It appears only for CarPlay on the car hotspot. **CarPlay audio** is the default. **Bluetooth media fallback** requires **Media audio ON** and Bluetooth selected in the vehicle’s Audio app; it turns all CarPlay audio and its microphone off. Use it only as a fallback, not to switch just phone calls. Changes save automatically and apply on the next CarPlay connection.

[Watch the Audio setup walkthrough](settings-walkthroughs.md#audio-and-calls) for the separate Android Auto, CarPlay and Shared sections.

[Watch the wireless CarPlay audio walkthrough](settings-walkthroughs.md#wireless-carplay-audio) for the separate hotspot and phone-call controls.

**Extra car ringtone** is Off by default so CarPlay supplies the ring. Turn it On only if you need an additional vehicle alert. **Android call settings** and **Android sound settings** open optional system pages; they are not required after setup is Ready.

## Keep the projected screen visible on GM

1. Open the vehicle’s native **Phone → Settings**.
2. Turn **Active Call OFF** (“Show active call view when answering call”).
3. Turn **Privacy ON** (“Only show call alerts in cluster”).

These affect the call display, not Bluetooth or OAL permission. Leave Android Auto’s Bluetooth Phone calls enabled.

## Check calls and Siri while parked

1. Receive a call and check Answer, End and a separate Reject attempt.
2. Ask the caller to confirm they hear you from the driver’s seat, and confirm their voice comes through the car speakers.
3. Try button-initiated Siri, then check music and navigation after the call. “Hey Siri” wake detection is handled separately by the iPhone.
4. Check again after a later reconnect.

### Limits and help

- The cluster may show **Unknown** or a number while CarPlay shows the contact name. Call approval does not change the car’s contact lookup.
- OAL’s native CarPlay integration supports single incoming calls, not outgoing, held or conference-call integration. Native controls vary by vehicle.
- If **Call setup unavailable** appears, disconnect iPhone Bluetooth for CarPlay calls or select **Car Bluetooth**. Follow any permission/account message shown in Audio.
- For silent calls, check microphone permission, the selected handler and the iPhone’s call-audio destination. Bluetooth calls need **Phone calls ON**.
- Returning from FM? Select OpenAutoLink in vehicle Audio and press normal **Play** if needed; there is no separate Resume audio button.

See [troubleshooting](troubleshooting.md) for problems and [wireless CarPlay setup](../README.md#wireless-carplay) for eligibility. [Advanced microphone diagnostics](microphone-diagnostic.md) are optional and are not needed for normal setup.
