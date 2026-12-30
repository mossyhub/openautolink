# Troubleshooting OpenAutoLink

Find the symptom below. After changing a setting, check the screen, touch controls and the feature you were trying to use.

See the [animated settings guide](settings-walkthroughs.md), including [fullscreen control placement](settings-walkthroughs.md#android-auto-fullscreen-controls) and [log upload and driver-display recovery](settings-walkthroughs.md#troubleshooting-settings).

## Record the exact environment

Before changing settings, record:

- vehicle, model year, AAOS version, and head-unit/radio information;
- phone and Android version;
- Android Auto version;
- OpenAutoLink car app version;
- selected transport;
- whether this is a fresh install, upgrade, or ignition reconnect.

Change one variable at a time.

## The car app cannot be installed on a GM vehicle

A production GM head unit does not permit ADB or APK sideloading. The GitHub car APK is not an installation path for that hardware. Follow [GM installation](install-gm.md) and publish a signed AAB through Google Play testing.

## Wireless WPP does nothing

For Android Auto 17.4+ confirm:

1. In **Settings → Connection**, **Phones** is **Android Auto** or **Both** and **How to connect** is **Wireless & USB**. Tap **Save changes**.
2. The car hotspot is on, and **Network name (SSID)**, **Wi-Fi passphrase** and **Car Wi-Fi BSSID** match it under **What you need → Wireless network**.
3. **Car Wi-Fi BSSID** is the hotspot’s Wi-Fi MAC in `aa:bb:cc:dd:ee:ff` form—not the Bluetooth MAC, phone MAC, all-zero, or broadcast address.
4. The phone is paired to the car, with Bluetooth **Phone calls** enabled. If the phone does not discover Android Auto after the update, remove the pairing on both devices and pair again.

If you previously used OpenAutoLink Companion, follow the [upgrade instructions](wireless-wpp.md#upgrade-from-openautolink-companion).

## Phone joins vehicle Wi-Fi but projection never renders

- Under **Connection → Advanced connection settings → Android Auto**, check that **Android Auto network interface** is the active interface for the car hotspot. OAL does not try other interfaces automatically.
- Set **Hotspot frequency in MHz (optional)** only if troubleshooting shows a channel mismatch.
- The hotspot must let the phone connect to the car app. If wireless still does not start, choose **USB only**, tap **Save changes**, and follow [USB Android Auto setup](../README.md#usb). This leaves the saved hotspot settings in place.

## Wireless disconnects or loops

- Forget and re-pair Bluetooth.
- Keep Bluetooth **Phone calls** enabled.
- Disable Bluetooth **Media audio** if the native vehicle media path competes with Android Auto.
- Remove duplicate saved vehicle Wi-Fi profiles if the access point has no internet.
- Give each phone a unique Bluetooth device name.

## Internet stops while connected to the vehicle

Projection does not require a paid vehicle data plan.

- If the vehicle access point has internet, a normal saved profile may remain useful.
- If it has no internet, forget the normal saved profile and let WPP request a local-only association.
- Android decides whether cellular or another Wi-Fi network remains the general internet path; behavior depends on the phone's concurrent-Wi-Fi support.

## USB asks every time

**Both USB Android Auto and USB CarPlay show two system USB access prompts on every connection on GM head units**, even if you check **Always open OpenAutoLink**, **Always allow** or **Use by default**, or save the choice. **Tap OK on both prompts each time.** This is a longstanding GM infotainment bug; OpenAutoLink cannot fix or bypass it.

The [example photo and setup warning](../README.md#gm-usb-prompts--android-auto-and-carplay) show an iPhone dialog with the checkbox already checked; USB Android Auto has the same limitation. These prompts are separate from OAL's **Switch / Stay here**, iPhone **Trust** and CarPlay local VPN consent. They are not evidence that your saved OAL settings were lost, and the warning does not apply to wireless projection.

## USB freezes or stalls

USB is confirmed on the maintainer's 2024 Blazer EV. Some users, including 2026 Equinox EV testers, reported freezes on earlier development builds. Those reports are useful debugging evidence but do not establish an Equinox-specific defect; app version, phone, cable, port, permissions, timing, and vehicle software may all contribute.

Capture:

- which physical USB port was used;
- cable type;
- whether the phone appeared in OpenAutoLink's picker;
- permission dialogs and their order;
- the last car log line before the freeze;
- whether the same phone works over WPP.

For the reported setup, call USB confirmed only after a current build produces a sustained rendered session. Do not generalize either a failure or success to the entire model without comparative evidence.

## Audio is doubled, silent, stale, or controlled by the wrong app

- Disable native copies of Spotify, YouTube Music, or similar apps on the head unit if both the native and projected sessions react to controls.
- Disable the phone pairing's Bluetooth **Media audio** when Android Auto should own media.
- **Android Auto:** keep Bluetooth **Phone calls** enabled for WPP and hands-free calls. **Paired CarPlay:** Bluetooth can handle calls separately; leave projected music and navigation on CarPlay. See [phone calls](phone-calls.md).
- Confirm media metadata and audible audio refer to the same current track.
- If audio continues after Stop or falls seconds behind the UI, capture logs showing the native audio event and the Kotlin `Audio stop applied`/pending-audio evidence.

## Wireless CarPlay connects briefly or shows a blank screen

For car hotspot connections, check the [wireless port profile](../README.md#wireless-port-profiles) in Advanced connection settings. Save the changes and capture a complete connection attempt in the diagnostic log.

- `stage=listener-ready` shows the profile and actual control port. `stage=port-bound` gives the role, transport, assigned port and number of earlier candidates skipped. `hotspot-port-unavailable` means the local bind failed for every candidate.
- If the listener opens but you see `outcome=no-tcp`, check hotspot association and whether the phone can reach the control endpoint. Fallback only happens on a local bind failure.
- If control authenticates but `eventConnected` never appears after `setupPorts`, check the event TCP and timing and keepalive UDP assignments. The tunnel and video ports are allocated later, when the phone requests those streams.

For a worked example, see the [GM AAOS 3.7 connection attempts and network measurements](gm-aaos-3.7-wireless-carplay.md).

## CarPlay is silent after returning from FM or another source

1. Select **OpenAutoLink** in the vehicle’s **Audio** app.
2. Press the vehicle’s normal **Play** control and check media volume. There is no separate Resume audio button.


Normal phone pause→play recovery makes one bounded MEDIA focus attempt per fresh authenticated edge. This also permits autoplay to interrupt another selected source; there is no separate recovery toggle or Resume button. If the problem continues, upload logs with the approximate time and what you heard. [Developer source-return details](carplay-source-return-recovery.md).

## CarPlay keeps pausing

- **Wireless CarPlay on the car hotspot:** If music keeps pausing, choose **Settings → Audio → CarPlay → Car hotspot audio → Bluetooth media fallback** and **CarPlay calls → Call handling → Car Bluetooth**. Enable **Media audio** and **Phone calls** for the iPhone, select **Bluetooth** in vehicle Audio, then tap **Save changes** in OAL and let CarPlay reconnect while parked. [Watch the setup animation](settings-walkthroughs.md#wireless-carplay-audio).
- **What changes:** CarPlay stays on screen, but CarPlay audio and the microphone are off. The vehicle handles sound and calls over Bluetooth. For separate CarPlay audio channels, use [wired USB CarPlay](../README.md#usb-1) with the iPhone unpaired from the vehicle’s Bluetooth.
- If you only want Bluetooth calls and playback is stable, leave **CarPlay audio** selected instead. Bluetooth media fallback is not required for Bluetooth calls.
- If pauses continue, [upload logs](settings-walkthroughs.md#troubleshooting-settings) and note the approximate time, connection mode, and selected vehicle Audio source. The workaround does not fix the pauses on the CarPlay audio route.

## USB settings saved but the display did not change

**Save changes** persists the next-session settings without interrupting an actual USB projection. The visible notice is **Saved. Unplug and reconnect USB to apply.** Physically unplug/reconnect, approve the system prompts and check the new session. Saving alone does not renegotiate the running display. Audio/call choices save independently; see [saving and reconnecting](../README.md#what-save-changes-does).

## Calls or Siri are silent, or call setup is unavailable

1. **Android Auto:** pair the phone with the car and keep Bluetooth **Phone calls ON**. **Assistant microphone → Car / Phone** changes assistant input only.
2. **Recommended USB CarPlay:** unpair the iPhone from car Bluetooth, select **Audio → CarPlay → CarPlay calls → Call handling → CarPlay**, and complete **Set up calls**. Allow the phone permission, enable **OpenAutoLink** in Calling accounts, and return. **Ready** updates automatically.
3. In **Audio → CarPlay**, follow **Enable microphone** or **Reconnect CarPlay** if shown. Reconnect USB after the call ends.
4. If using **Car Bluetooth** for calls, check **Phone calls ON / Media audio OFF**, reconnect the pairing if the vehicle has not applied the profile change, and check the iPhone’s call-audio destination. If Siri or navigation prompts are silent on the car hotspot, confirm **Car hotspot audio → CarPlay audio**.

Do not enable microphone overrides or call experiments for normal setup. For persistent microphone trouble, see the optional [parked diagnostic](microphone-diagnostic.md).

## The native Phone app replaces Android Auto or CarPlay during calls

In the vehicle’s **Phone → Settings**, turn **Active Call OFF** and **Privacy ON**. These change the display only; Android Auto still needs Bluetooth Phone calls enabled. See [phone calls](phone-calls.md).

## The cluster shows Unknown instead of the caller’s name

Some GM cluster displays use a phone number or their own contact lookup even when CarPlay shows the name. This is a known display limitation; repeating OAL account approval will not fix it.

## Steering-wheel controls affect the wrong player

- Disable duplicate native media apps.
- Open **Settings → Input** and verify the custom mapping.
- Save changes and test against the current active Android Auto session.
- Remember that the vehicle's own voice button may remain reserved for its native assistant on some platforms.

## Cluster navigation or media is missing

Treat cluster navigation and media as separate integrations.

To return to native navigation icons/HUD, open **Settings → Secondary displays**, turn **Driver-display video** off, then tap **Save changes**. USB: unplug and reconnect to apply. Wireless reconnects automatically when no call is active. There is no separate per-screen enable switch to coordinate. See [driver-display settings](secondary-presentation.md).

- Confirm main-screen projection works first.
- Start an active route and check for visible turn updates, not only a binding/status message.
- Check media independently.
- On a new vehicle, report cluster support as unknown until visible output is observed.

## Driver-display maps do not appear after first enabling

Driver-display video is off by default. Open **Settings → Secondary displays**, enable **Driver-display video**, then select **Save changes**. **After first enabling it, manually restart the GM head unit:** while parked, hold the steering-wheel **End Call** button for about **30 seconds**, then wait for the head unit to restart itself. For USB, unplug and reconnect after saving; wireless reconnects automatically when safe.

On GM, choose maps OR native navigation icons/HUD guidance—not both, due to privileged-access restrictions. See [Driver-display settings](secondary-presentation.md) for mode selection and the optional Directions area editor. **Done** in that editor returns a draft; it does not replace **Save changes**.

## Driver-display video stays black after changing pages

Driver-display video may occasionally be black. Select the driver-display page used for maps, tap the **floating OAL logo/menu button** on the main infotainment screen and choose **Restore driver display video**. This retries the current video window without using the full **Reconnect** action.

<img src="screenshots/oal-menu-button.png" alt="Floating OAL logo button that opens the controls menu" width="140">

![OAL controls: choose Restore driver display video, not Reconnect or Restore button positions](screenshots/oal-driver-display-restore-menu.png)

If the menu says **Reconnect required to enable driver display**, the current connection has no negotiated secondary video stream. Use the existing **Reconnect** action while the maps page is selected. If restoration fails, upload logs before reconnecting or restarting OAL.

## H.265 or high resolution behaves badly

- Use GAL 6.0, the current default.
- Return video negotiation to Auto before forcing a codec/resolution.
- Test H.264 at a lower tier as a compatibility control.
- Record decoder name, resolution, frame rate, and whether the first frame rendered.

## Collecting useful logs

Use the car app’s built-in logging/export controls. Turn on **File Logging** before reproducing the issue, then use the configured private upload if available.

Name the real-world action and approximate time, but do not assume car and phone clocks are identical. Include the last known good action and the visible outcome.

Never include:

- Wi-Fi passwords;
- Google or Play credentials;
- signing keys/passwords;
- invitation tokens;
- unrelated personal data.

When reporting a fix, describe what now works—for example, stable video and working touch after reconnecting.
