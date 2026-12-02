# OpenAutoLink settings walkthroughs

Set up or adjust projection while parked. Tap the **floating OAL button** (not the fixed green logo in the center), then **Settings**. The floating button may be wherever you last moved it. These short animations illustrate the controls using current in-app labels; they are not recordings of a successful connection. Each animation has written steps below it or in its section.

- [Connection and startup](#connection-and-startup) · [Wireless Android Auto](#wireless-android-auto) · [Wireless CarPlay](#wireless-carplay) · [Switch phones](#switch-phones)
- [Screen mode](#screen-mode-and-the-gm-bar) · [Android Auto fullscreen controls](#android-auto-fullscreen-controls) · [CarPlay fullscreen controls](#carplay-fullscreen-controls)
- [Video quality](#video-quality) · [Text and icon size](#text-and-icon-size) · [Audio and calls](#audio-and-calls) · [Wireless CarPlay audio](#wireless-carplay-audio)
- [Driver display](#driver-display) · [Directions area](#directions-area) · [EV and routing](#ev-and-routing) · [Troubleshooting](#troubleshooting-settings)

**Applying changes:** Connection, video, layout and routing drafts use **Save changes**. Wireless reconnects automatically when safe. For an active USB session, **unplug and reconnect** after saving. Screen mode changes immediately; the audio page saves its choices as you make them. **Done** in a layout editor only returns the draft to Settings.

## Connection and startup

![Choose phone types, find the wireless startup option, or choose USB only and save](screenshots/settings/connection-choices.gif)

1. Open **Connection**. Under **Phones**, choose **Android Auto**, **CarPlay**, or **Both**.
2. Choose **Wireless & USB** to allow wireless, or **USB only** to keep wireless discovery off without erasing wireless setup.
3. With **Both** and **Wireless & USB**, choose **Connect automatically** or **Ask which phone to use** under **At startup**. Automatic startup allows either configured phone type to connect wirelessly on a new drive. The optional prompt chooses a protocol, not a particular paired Android phone.
4. Tap **Save changes**. For wired setup, use a data-capable cable and respond to system or phone prompts. See the [GM USB prompt and setup instructions](../README.md#gm-usb-prompts--android-auto-and-carplay).

## Wireless Android Auto

![Choose Wireless and USB, enter the car hotspot details and save](screenshots/settings/android-auto-wireless.gif)

1. With Android Auto 17.4 or newer, pair the phone in the vehicle and keep Bluetooth **Phone calls** on. In OAL **Connection**, choose **Android Auto** or **Both** and **Wireless & USB**.
2. Under **What you need → Wireless network**, enter **Network name (SSID)**, **Wi-Fi passphrase** and **Car Wi-Fi BSSID**. The BSSID is the hotspot’s Wi-Fi MAC, not the car’s Bluetooth MAC.
3. Tap **Save changes**. Android Auto joins the hotspot during the Bluetooth handoff; there’s no need to join it manually. If wireless does not start, see the [WPP guide](wireless-wpp.md) for hotspot compatibility, upgrade instructions and USB recovery.

## Wireless CarPlay

![Illustrated CarPlay setup: enter the hotspot settings and head unit Bluetooth address, then save](screenshots/settings/carplay-wireless.gif)

1. While parked, pair the iPhone in the car’s **Bluetooth settings** and leave Bluetooth and Wi-Fi on. In **Connection**, choose **CarPlay** or **Both**, then **Wireless & USB**.
2. Under **What you need**, enter the hotspot settings and **Head unit Bluetooth MAC (required)**. Use the car’s real Bluetooth address, not the phone’s address or the hotspot BSSID.
3. Tap **Save changes** and approve CarPlay on the iPhone if asked. CarPlay sends the hotspot details during setup and normally joins automatically; there’s no iPhone to select in OAL Settings. For missing identity or custom networking, see [wireless CarPlay setup and scope](../README.md#wireless-carplay).

**Which MAC address?** **Car Wi-Fi BSSID** is the hotspot’s Wi-Fi access point MAC, used for Android Auto. **Head unit Bluetooth MAC (required)** is the vehicle infotainment unit’s Bluetooth address, used for wireless CarPlay. If you enable **Both**, fill each into its own field. Use the same car hotspot SSID and passphrase for both. The values in these animations are examples, not values to copy.

## Switch phones

![Tap the floating OAL button, choose Switch phone, then select the phone in GM Devices, shown with device names hidden](screenshots/gm-wireless-phone-switch.gif)

**Switch phone** is optional, not part of setup. While parked, tap the **floating OAL button → Switch phone** to end the current projection and open the car’s **Phones / Devices** settings. Connect the phone you want and return to OAL if needed. If Android Auto doesn’t start, use **Connect Android Auto** when offered. The action is not shown in USB-only mode or during wired projection. **Reconnect** retries the connection; it does not select a phone.

## Screen mode and the GM bar

![Select a screen mode in Display, then swipe down from the top in Fullscreen to show the GM bar](screenshots/settings/display-mode.gif)

Open **Display → Shared**. New installations start with **System UI visible**; existing saved choices take priority. **Fullscreen** requests hidden system bars and takes effect immediately. In Fullscreen, **swipe down from the top of the screen to show the GM bar again**. If controls are clipped on a curved screen, use the editor for your protocol below or return to **System UI visible**.

## Android Auto fullscreen controls

![Open Display, choose Fullscreen, tap Edit control area, drag an edge inward, tap Done and save](screenshots/settings/android-auto-control-area.gif)

1. With **Fullscreen** selected, open **Display → Keep controls visible → Edit control area**. This is Android Auto’s main-screen control-area editor. These custom edges are not sent in **System UI visible** mode.
2. Drag the edges inward where controls are clipped and tap **Done**.
3. Tap **Save changes** and reconnect, then check the controls while parked. The phone and its apps decide placement; backgrounds may extend beyond the control area. **Video fit** separately chooses between letterboxing and cropping; neither it nor DPI replaces this editor.

## CarPlay fullscreen controls

![Scroll to CarPlay in Display, choose Calibrate safe controls, drag an edge inward, tap Done and save](screenshots/settings/carplay-safe-controls.gif)

1. Open **Display**, scroll to **CarPlay → CarPlay safe area**, and tap **Calibrate safe controls**. This is separate from the Android Auto editor.
2. Drag the edges inward where controls are clipped, then tap **Done**. The editor uses percentage-based insets; the background may still extend past the safe area.
3. Tap **Save changes** and reconnect, then check the controls while parked. **CarPlay UI scale** and **CarPlay status bar** change size and placement respectively; they do not detect curved screen edges.

## Video quality

![Find the separate Android Auto and CarPlay resolution and codec controls in Video, then save](screenshots/settings/video-quality.gif)

- **Android Auto:** Start with **Auto (Recommended)**. If video looks soft, try **Manual → Video Codec → H.265 / HEVC** and **AA Resolution → 1440p (2560×1440)** if supported. Leave **GAL / PDK protocol version** at **6.0** for the verified HEVC path. Step down if it stutters or fails.
- **CarPlay:** Start with **Automatic** under **Resolution / detail** and **Automatic (H.264 + qualified HEVC)** under **Codec**. **Manual** can offer 1440p; **Fit to window (standard detail tiers)** preserves screen aspect for standard tiers. If video fails, try **H.264** or lower detail.
- Tap **Save changes** and reconnect. Decoder support and screen geometry vary. Use [Text and icon size](#text-and-icon-size) for sizing rather than raising resolution.

## Text and icon size

![Find Android Auto DPI and CarPlay sizing and status bar settings in Display, then save](screenshots/settings/ui-size.gif)

- **Display → Android Auto → AA Display Density (DPI):** Leave **Auto DPI** on by default. For manual DPI, turn it off, and set **Layout Width Target → Off** if shown so it does not override the slider. Higher DPI gives larger text and icons at the same video resolution. The optional fixed layout-width presets are a separate alternative.
- **Display → CarPlay → CarPlay UI scale:** Leave **Auto sizing** on, or turn it off and drag **Manual UI size** toward **Smaller UI** or **Larger UI**. **Show exact calibration** is optional. **CarPlay status bar** controls placement only.
- **Save changes**, reconnect and check the new layout. [Detailed sizing guidance](../README.md#adjust-text-icons-and-ui-size).

## Audio and calls

![Open Audio for Android Auto assistant mic, CarPlay call setup and mic, or the vehicle Audio shortcut](screenshots/settings/audio-and-calls.gif)

- **Audio setup** groups Android Auto, CarPlay and Shared controls. Audio controls autosave; **Save changes** also applies pending settings and reconnects wireless projection when safe.
- **Audio → Android Auto → Assistant microphone:** Leave **Car** on unless you want the phone mic for the assistant. This does not change call routing; Bluetooth **Phone calls** still carries calls.
- **Audio → CarPlay → CarPlay calls:** For recommended USB CarPlay, select **CarPlay** under **Call handling**, leave **Extra car ringtone** off, and tap **Set up calls**. Allow phone permission and enable **OpenAutoLink** in Android **Calling accounts**. Return and check **Ready**. If Android phone permission is already granted but the calling account is still off, the action says **Continue to calling accounts** instead.
- **Audio → CarPlay:** Allow microphone access if requested. If reconnect is requested, reconnect after the call ends.
- **Audio → Shared → Open OpenAutoLink in vehicle Audio:** Use the shortcut where supported; otherwise select OpenAutoLink in the vehicle’s native Audio app. Choose music in the phone’s projected UI. For the Bluetooth call alternative, microphone recovery and GM Phone app preferences, see [calls and microphones](phone-calls.md).

## Wireless CarPlay audio

If music keeps pausing on wireless CarPlay, try Bluetooth for media and calls on the car hotspot, or switch to USB CarPlay. This does not fix pauses on the CarPlay audio route.

![Illustrated walkthrough: choose Bluetooth media fallback and Car Bluetooth, or switch to USB CarPlay](screenshots/settings/wireless-carplay-audio.gif)

1. While parked, open **Settings → Audio → CarPlay**. Under **Car hotspot audio**, select **Bluetooth media fallback**.
2. Under **CarPlay calls → Call handling**, select **Car Bluetooth**.
3. In the vehicle’s Bluetooth settings for the iPhone, enable **Media audio** and **Phone calls**. Select **Bluetooth** in the vehicle’s **Audio** app.
4. Return to OAL, tap **Save changes**, and let CarPlay reconnect. The audio route takes effect on the next connection.

CarPlay stays on screen, but the car handles sound and calls over Bluetooth. **CarPlay audio and its microphone are off.** For separate audio channels, follow the [wired USB CarPlay setup](../README.md#usb-1) and leave the iPhone unpaired from the vehicle’s Bluetooth. **Settings → Connection → USB only → Save changes** also prevents OAL from starting wireless projection.

If playback is stable and you only want the car to handle calls, choose **Car Bluetooth** for calls but keep **CarPlay audio** for sound. Leave **Phone calls** on and **Media audio** off for the iPhone in the vehicle, then select **OpenAutoLink** in vehicle Audio.

## Driver display

![Turn on driver-display video if wanted, choose an Android Auto or CarPlay view, and save](screenshots/settings/driver-display.gif)

Open **Secondary displays → Driver-display video**. On GM, keep it off for native guidance icons/HUD or turn it on for maps; they cannot be shown together. Depending on the selected display, choose **Cluster** or **Auxiliary** for Android Auto, or **Apple's cluster view**, **Map only**, or **Turn card only** for CarPlay. These settings are separate from the main screen. Save and follow the [GM first-time restart and display-specific instructions](secondary-presentation.md#enable-it).

With driver-display video on, **Android Auto video resolution** defaults to **1080p · H.265** and falls back to **720p · H.264** if the head unit does not qualify. A saved resolution takes priority, and saved video Off stays off. CarPlay’s driver-display settings are unchanged.

## Directions area

![Open the selected driver display's Directions area, resize the green box, tap Done and save](screenshots/settings/directions-area.gif)

In **Secondary displays**, select the driver display and open **Directions area**. Move the green box or resize it using a corner handle. Tap **Done**, then **Save changes**, then reconnect. This changes where the turn card can draw, not the full map or the main display. Check with guidance active; in Apple Maps, open **CarPlay Home** on the main screen to see the card on the driver display. See [preview availability and how to verify the result](secondary-presentation.md#directions-area).

## EV and routing

![Open EV and routing, inspect vehicle readouts, and find experimental CarPlay EV data](screenshots/settings/ev-and-routing.gif)

Under **EV & routing**, review the car’s battery and range. Android Auto shares data automatically when available. **Apple Maps → CarPlay EV data** is on by default for eligible vehicle data; a saved Off choice stays off. If you change it, save and reconnect. Estimates are experimental; use the vehicle’s gauge and native charging guidance. See [CarPlay EV setup](carplay-ev-pilot.md) and [Android Auto EV limitations](ev-range.md).

## Troubleshooting settings

![Find the diagnostics dashboard, file logging, private log upload, and Restore driver display video](screenshots/settings/troubleshooting-settings.gif)

- Open **Diagnostics → Open Diagnostics Dashboard** for system and network information or [parked microphone diagnostics](microphone-diagnostic.md). These are not setup requirements.
- From the floating OAL button, use **File Logging** before reproducing an issue and the configured **Upload Logs** afterward, where offered. Each app uploads only its own logs. Do not post passwords or unredacted logs publicly.
- For a black driver-display map, select the maps page and choose **Restore driver display video** from the floating control when available. See [Troubleshooting](troubleshooting.md).

### Advanced settings you usually do not need

**Connection → Advanced connection settings** contains network and authentication settings. **Settings → Input → Driving restrictions** contains the single **Always in Park** control shared by Android Auto and CarPlay; it is off by default, so leave it off for ordinary driving. On GM, native vehicle Phone settings are not OAL settings. Use the [call instructions](phone-calls.md) for the distinction.
