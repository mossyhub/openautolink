<p align="center">
  <img src="assets/play_store_512.png" alt="OpenAutoLink" width="128">
  <br><br>
  <a href="https://buymeacoffee.com/mossyhub">
    <img src="https://img.shields.io/badge/Buy%20Me%20A%20Coffee-Support%20OpenAutoLink-FFDD00?style=for-the-badge&logo=buymeacoffee&logoColor=000000" alt="Buy Me a Coffee" width="280">
  </a>
</p>

# OpenAutoLink — Android Auto & Apple CarPlay

> Bring Android Auto and Apple CarPlay to Android Automotive OS head units.<br>
> Phone projection on the car's existing screen. No SBC, dongle, or additional projection hardware.

OpenAutoLink runs on the vehicle's **Android Automotive OS (AAOS)** head unit. Android Automotive is the car's operating system; **Android Auto and Apple CarPlay are the phone-projection experiences** that OAL receives. OAL does not replace the car's operating system.

Android Auto and CarPlay share one app, with independent connection settings. **USB CarPlay is supported alongside wireless and USB Android Auto.** Wireless CarPlay has projected on the maintainer’s Blazer; hands-off wake and phone switching are still being validated.

[Releases](https://github.com/mossyhub/openautolink/releases/latest) · [Installation](#installation) · [Connection quick start](#quick-start-choose-your-connection-mode) · [Android Auto setup](#android-auto-setup) · [CarPlay setup](#carplay-setup) · [Compatibility](docs/compatibility.md) · [Troubleshooting](docs/troubleshooting.md) · [XDA discussion](https://xdaforums.com/t/open-source-openautolink-wireless-android-auto-bridge-for-aaos-gm-evs.4785192/)

[![CI](https://github.com/mossyhub/openautolink/actions/workflows/ci.yml/badge.svg)](https://github.com/mossyhub/openautolink/actions/workflows/ci.yml)
[![Release](https://github.com/mossyhub/openautolink/actions/workflows/release-apk.yml/badge.svg?event=release)](https://github.com/mossyhub/openautolink/releases/latest)

> [!IMPORTANT]
> Install on a locked GM vehicle through your own Google Play Console app's **dedicated Android Automotive OS Internal Test**. APK sideloading is not supported on these head units.
>
> **Create your personal AAB at [oal.mossyg.com](https://oal.mossyg.com)** in a desktop Chrome or Edge browser—no source editing, desktop download or Android SDK setup.
>
> Save the required encrypted web identity backup for updates. CarPlay also needs your own compatible, authorized authentication pair; the builder does not supply it.
>
> [Create your AAB](docs/build-aab.md) · [Internal Test installation](docs/install-gm.md) · [CarPlay authentication](docs/carplay-private-mfi-assets.md)

## Quick start: choose your connection mode

While parked, tap the **floating OAL button → Settings → Connection**.

1. **Phones:** Choose **Android Auto**, **CarPlay**, or **Both**. This tells OAL which types of phones can project, not which individual phone to use.
2. **How to connect:** Choose **Wireless & USB** to allow wireless without losing USB, or **USB only** to keep wireless discovery off without erasing wireless setup.
3. If you chose **Both** and **Wireless & USB**, set **At startup** to **Connect automatically** or **Ask which phone to use**. Tap **Save changes**.

![Connection quick start: choose Android Auto, CarPlay or Both; choose Wireless and USB or USB only; set startup behavior and save](docs/screenshots/settings/connection-choices.gif)

Next: [Wireless Android Auto setup](#current-wireless-path-wpp) · [Wireless CarPlay setup](#wireless-carplay) · [Wired-only setup](#wired-only-projection).

## Driver-display maps — OAL 0.1.575

Show Android Auto or Apple CarPlay maps on the driver display as well as the main infotainment screen.

**Disabled by default:** on GM, driver-display maps replace native navigation icons and HUD guidance. You can choose maps or native guidance, not both. GM's privileged-access restrictions prevent OAL from keeping both active together; this trade-off is why the feature ships turned off.

Enable **Settings → Secondary displays → Driver-display video**, then **Save changes**. **After first enabling it, manually restart the GM head unit:** while parked, hold the steering-wheel **End Call** button for about **30 seconds**, then wait for the head unit to restart itself.

When driver-display video is enabled, Android Auto defaults to **1080p · H.265**, falling back to **720p · H.264** if the head unit does not qualify for 1080p. Explicitly saved resolutions and video Off are preserved. CarPlay is unchanged.

**Your phone controls what appears on the driver display.** OAL does not generate that view; it displays the video supplied by Android Auto or CarPlay and your navigation app, with some layout customization options. The layout and information shown can therefore change as Android Auto, iOS/CarPlay and your navigation apps are updated.

### Android Auto

![Android Auto maps on the driver display and main infotainment screen of a Chevrolet Blazer](docs/screenshots/android-auto-driver-display.jpg)

### Apple CarPlay

![Apple CarPlay maps on the driver display and main infotainment screen of a Chevrolet Blazer](docs/screenshots/carplay-driver-display.jpg)

Android Auto provides **Cluster** and **Auxiliary** views. CarPlay offers **Apple's cluster view** (the default), **Map only**, and **Turn card only** under **CarPlay display view**. A turn card needs active route guidance; iOS and the navigation app decide its contents and layout. Try **Directions area** to fit the directions card to your car’s screen; it does not resize the map video. Tap **Done**, then **Save changes** and reconnect. See the [driver-display walkthrough](docs/settings-walkthroughs.md#driver-display), [Directions area animation](docs/settings-walkthroughs.md#directions-area) and [how to check the result](docs/secondary-presentation.md#check-the-result-after-saving).

### If the driver display is black

Driver-display video may occasionally be black. Select the maps page on the driver display, then tap the **floating OAL logo/menu button** on the main infotainment screen and choose **Restore driver display video**. This retries the video window without using the full **Reconnect** action.

The floating button may be in a different position if you have moved it.

<img src="docs/screenshots/oal-menu-button.png" alt="Floating OAL logo button that opens the controls menu" width="140">

![OAL controls menu with Restore driver display video](docs/screenshots/oal-driver-display-restore-menu.png)

## Connection choices

[Watch the connection and startup walkthrough](docs/settings-walkthroughs.md#connection-and-startup), or jump to [wireless Android Auto](docs/settings-walkthroughs.md#wireless-android-auto) or [wireless CarPlay](docs/settings-walkthroughs.md#wireless-carplay).

In **Both**, choose **Connect automatically** or **Ask which phone to use** under **At startup**. The parked startup prompt chooses a protocol without changing your saved phone setup.

With **Connect automatically**, OAL allows both configured phone types to connect wirelessly on a new drive, regardless of which one was projecting when the car turned off. The first eligible connection can take the screen.

**Optional: switch phones while parked.** Tap the **floating OAL button → Switch phone** to end the current projection and open the car’s **Phones / Devices** screen. Connect the phone you want there, then return to OAL if needed. On cars without a supported Phones screen, OAL opens system Bluetooth settings when available. **Switch phone** doesn’t appear in USB-only mode or during wired projection. **Reconnect** retries the connection; it does not select a phone.

![Walkthrough: tap the floating OAL button shown at bottom left, tap Switch phone, then choose a phone on the GM Devices screen, shown with device names hidden](docs/screenshots/gm-wireless-phone-switch.gif)

Choose **Android Auto**, **CarPlay**, or **Both**, then tap **Save changes**. Only the selected phone types can start new OpenAutoLink connections. **Wireless & USB** enables wireless for the selected phone types and keeps USB available. **USB only** turns off wireless discovery without erasing its setup. An active USB session applies saved changes after you unplug and reconnect.

| Protocol and transport | Setup | Notes |
|---|---|---|
| Android Auto, Wireless (WPP) | Bluetooth pairing and a compatible car hotspot | For Android Auto 17.4+. A paired phone can request wireless projection without waiting for GM's connected-phone report. See the [WPP guide](docs/wireless-wpp.md). |
| Android Auto, USB | Data-capable USB cable | GM shows [two USB access prompts on every connection](#gm-usb-prompts--android-auto-and-carplay), even with the choice saved. |
| CarPlay, USB | USB cable; leave iPhone unpaired from car Bluetooth | No iPhone companion. Car microphone for calls/Siri; one-time call setup. Requires your authentication files and USB/VPN approval. [GM USB prompts](#gm-usb-prompts--android-auto-and-carplay). |
| CarPlay, Wireless | Bluetooth pairing and the car Wi-Fi network | No iPhone companion. Ring0 pilot; startup and switching still need vehicle validation. |

Check the source revision and release notes for your installed build. USB hot-plug handoff is implemented, but current vehicle validation is still pending.

## What OAL provides

### Shared application

- One car app for Android Auto and CarPlay.
- One draggable OAL-logo controls menu. Audio/call preferences save automatically; connection, video and display changes use **Save changes**. Wireless reconnects automatically when safe. For an actual USB connection, saving persists the next-session settings without stopping projection; unplug and reconnect physically to apply.
- Open the vehicle’s media view with **Settings → Audio → Shared → Open OpenAutoLink in vehicle Audio**.
- Configurable display layout, safe areas and video sizing for wide AAOS screens.
- Built-in diagnostics, optional log upload and network/vehicle inspection tools.
- Separate Android Auto and CarPlay settings; one phone projects at a time.
- Temporary USB hot-plug: when a phone arrives during active or connecting projection, choose **Switch** or **Stay here** without changing either protocol's saved connection mode.

### Android Auto

- **Wireless WPP and direct USB**, without additional projection hardware.
- **EV data in Google Maps**: vehicle battery, range, charge-port data and a configurable energy model. See [EV range estimates](docs/ev-range.md).
- **Instrument-cluster navigation and media metadata** on supported vehicles. Navigation-app support varies.
- **Phone calls**, microphone, steering-wheel controls and ignition reconnects.
- **H.264, H.265 and VP9 video**, with manual 1440p (2560×1440) and 4K (3840×2160) tiers and portrait equivalents, subject to phone/decoder support.
- **Automatic video sizing prefers 1440p** where supported; 4K can be selected manually.

### CarPlay

- No iPhone companion app or additional projection hardware.
- **USB projection**, with wireless connection retained separately for development.
- **USB CarPlay music, navigation and touch controls**. Leave the iPhone unpaired from car Bluetooth for the recommended setup.
- **Car microphone for calls and button-initiated Siri**, enabled in normal operation.
- **Native incoming-call display and steering-wheel Answer/Reject/End** on supported vehicles after one-time [call setup](docs/phone-calls.md).
- **Multi-touch gestures**, including map pinch-to-zoom.
- **Adjustable video quality, Fit to window and safe-control calibration** for wide or curved screens.
- **Music information and artwork on supported vehicle displays**. Cluster route guidance is still being refined.
- Night-mode and vehicle-data integration.

## Installation

### Car app on a locked GM vehicle

1. [Create your AAB on the website](docs/build-aab.md#create-your-aab) and save the required encrypted identity backup.
2. Follow the [Internal Test installation guide](docs/install-gm.md): register with Google, create a free app, select **dedicated Android Automotive OS → Internal testing**, upload, enroll the car's Google account, and select the **car** in Google's web install picker.

Check Google's **US$25 one-time registration fee and Android-device verification requirement for new personal accounts before paying**, especially if you only own an iPhone. Check that your car is eligible for installation before uploading.

For CarPlay, include your own [authorized authentication pair](docs/carplay-private-mfi-assets.md). For updates, restore your latest web backup, keep the **same application ID and upload key**, and upload a higher-version AAB to the same Internal Test. [Desktop builder documentation](docs/desktop-builder.md) remains available, but desktop downloads are not published yet.

The car itself needs internet-connected Wi-Fi or its data service; [an OnStar data plan is not required](#car-internet-no-onstar-data-plan-required).

The car APK on [GitHub Releases](https://github.com/mossyhub/openautolink/releases/latest) is for AAOS systems/emulators that permit APK installation. **It cannot be sideloaded onto a locked GM production head unit.**

### GM setup

After first installing OAL, or first enabling **Driver-display video**, manually restart the GM head unit. While parked, hold the steering-wheel **End Call** button for about **30 seconds**, then wait for the head unit to restart itself.

**Driver-display video is off by default.** Open **Settings → Secondary displays**: leave **Driver-display video** off for native navigation icons/HUD, or turn it on for Android Auto or CarPlay maps on the driver display. Tap **Save changes**. USB: unplug and reconnect to apply.

On GM, video disables navigation icons on the driver display and HUD. GM’s privileged-access restrictions mean it’s video or native guidance—not both. See [driver-display settings](docs/secondary-presentation.md) for AA modes and the Directions area editor.

### Car internet: no OnStar data plan required

**You do not need an OnStar data subscription to install or use OAL.** Without a vehicle data plan, connect **the car itself** to a Wi-Fi network with working internet, such as your home Wi-Fi, to download OAL through Google Play. A local car hotspot used for wireless Android Auto is not, by itself, an internet connection for the car.

**Keep your car's apps updated—not just OAL.** Like your phone, the car has a Play Store and apps that receive regular updates. Without an OnStar data plan, give **the car itself** internet access regularly:

- **At home:** save your home Wi-Fi in the car's network settings. When parked within range, leave the infotainment system on for a while so Google Play has time to download app updates.
- **Away from home:** connect the car to your phone's Wi-Fi hotspot **at least once a week, or more often**. I turn on my phone's hotspot on most drives to give the car frequent opportunities to stay up to date. Hotspot use draws on your phone's data allowance.

Enable automatic app updates in the car's Play Store and check for pending updates occasionally. Downloads depend on Play Store settings, connection quality and vehicle software; simply saving a Wi-Fi network does not guarantee updates while the car is off. This is routine care for all the car's Play Store apps, not an OAL-only requirement.

OAL's phone-projection connection does not require a paid OnStar data plan. Online navigation, music and other phone-app services still need their own internet connection, normally your phone's mobile data.

### Android phone

Use **Android Auto** on the phone; no separate OpenAutoLink phone app is needed. **Upgrading from a build that used OpenAutoLink Companion? Update the car app to 0.1.620 or newer first, then uninstall OpenAutoLink Companion from the Android phone. Do not uninstall Android Auto.** Your car app keeps its saved hotspot name, passphrase and BSSID.

### iPhone

No OAL iPhone companion is required. Use a data-capable USB cable and your own [authorized authentication pair](docs/carplay-private-mfi-assets.md), then follow [CarPlay USB setup](#usb-1).

### Other AAOS systems

Install the car APK only if the platform permits it. Bluetooth, networking, audio and vehicle integration vary by platform. Reports from Polestar and other non-GM AAOS vehicles without built-in phone projection are welcome.

## Wireless port profiles

Under **Settings → Connection → Advanced connection settings**, choose **Wireless port profile** and tap **Save changes**. This affects wireless CarPlay on the car hotspot and direct wireless Android Auto (WPP). USB and CarPlay shared Wi-Fi/LAN are unchanged.

**GM EV AAOS** is the default. It preserves the original port assignments. It requires TCP 7000 for CarPlay control. If that port is occupied, choose a matching preset or use **Custom**.

| Function | Transport | GM EV AAOS ports in priority order |
|---|---|---|
| CarPlay control | TCP | `7000` |
| Events, video, iAP2 tunnel, buffered audio | TCP | Each uses `5000, 5001, 6030, 6031, 30514, 30515, 1935` |
| Timing, keepalive, audio data, audio control | UDP | Each uses `5020, 6000, 6003, 6004, 6011` |
| Android Auto WPP | TCP | `7000, 5000, 5001, 6030, 6031, 1935, 30514, 30515` on `ap_br_swlan0`. Android selects the port elsewhere. |

**GM AAOS 3.7** uses fixed CarPlay ports on the vehicle hotspot. On the tested 2025 Silverado, wireless CarPlay required setting **Network interface** to `br0` under **Manual network** and selecting **IPv4**. Other vehicles may use a different hotspot interface. For the tested audio setup, choose **Settings → Audio → CarPlay → Car hotspot audio → Bluetooth media fallback** and select the iPhone in GM’s Bluetooth audio source. The preset changes ports only. See the [GM AAOS 3.7 setup and network measurements](docs/gm-aaos-3.7-wireless-carplay.md).

| Function | Transport | GM AAOS 3.7 ports |
|---|---|---|
| Control, events, video, iAP2 tunnel | TCP | `5000`, `5001`, `6030`, `30515` respectively |
| Buffered audio | TCP | `0` (unused with Bluetooth media fallback) |
| Timing, keepalive, audio data, audio control | UDP | `5020`, `6000`, `6003`, `6011` respectively |
| Android Auto WPP | TCP | `5000, 5001, 6030, 30515` in order (vehicle testing pending) |

**Custom** lets you edit each function independently. OAL does not scan for ports. Before using Custom, run your own port scan from a laptop connected to your vehicle’s hotspot to check which TCP and UDP ports are reachable. A scan only tests reachability to a listening socket; it does not tell you whether OAL can bind that port. The WPP field applies on the selected interface. **Restore GM EV AAOS defaults** fills all ten fields with the GM EV AAOS values. Save to keep the changes.

- `0` alone asks Android to choose an available port for each socket.
- `7011` requires that exact port. There is no fallback.
- `7011, 8000-8010, 9000` tries 7011, then 8000 through 8010 inclusive, then 9000. An exhausted list fails without switching to automatic assignment.
- Use unique ports from 1024 to 65535 within each field (up to 256 characters and 256 candidate ports, counting expanded ranges). Different fields may overlap. Functions needing several simultaneous sockets need several available ports or `0`.

For a fixed CarPlay control port with automatic secondary connections, set **Control** to the desired port and every other CarPlay field to `0`. A successful bind does not establish firewall reachability. A phone timeout does not rotate ports. See [wireless connection diagnostics](docs/troubleshooting.md#wireless-carplay-connects-briefly-or-shows-a-blank-screen).

Switching to a built-in profile preserves your saved Custom fields.

## Android Auto setup

### Current wireless path: WPP

![Wireless Android Auto: enter the hotspot name and password, then the Wi-Fi access point MAC](docs/screenshots/settings/android-auto-wireless.gif)

For Android Auto 17.4 or newer:

1. Install or update OpenAutoLink on the car and enable the car hotspot. Pair the phone over Bluetooth and keep **Phone calls** enabled. **Media audio** may be disabled.
2. In **OAL → Settings → Connection**, select **Android Auto** or **Both** under **Phones**, then choose **Wireless & USB** under **How to connect**.
3. Under **What you need → Wireless network**, enter or verify the car hotspot’s **Network name (SSID)**, **Wi-Fi passphrase**, and **Car Wi-Fi BSSID**. The BSSID is the hotspot’s Wi-Fi MAC, not the car’s Bluetooth address. Use six colon-separated hex pairs (for example, `02:11:22:33:44:55`); all-zero and broadcast addresses are invalid. See the [WPP guide](docs/wireless-wpp.md) for help finding the BSSID.
4. Tap **Save changes** and approve Android Auto on the phone if asked.

On compatible setups, Android Auto joins the hotspot automatically during the Bluetooth handoff. You don’t need to join it yourself. Bluetooth **Phone calls** carries cellular call audio separately. The **Audio → Android Auto → Assistant microphone** choice does not change call routing.

Wireless projection needs a compatible hotspot that lets the phone reach the car app. If wireless does not start, check the [WPP guide](docs/wireless-wpp.md) or use [USB](#usb).

### USB

1. Open **Settings → Connection**, select **Android Auto** or **Both**, then **USB only** and tap **Save changes**.
2. Pair the Android phone with the car and keep Bluetooth **Phone calls** enabled. Calls use the car’s Bluetooth hands-free system and microphone, even with USB projection.
3. Connect a data-capable USB cable and [accept both GM USB prompts](#gm-usb-prompts--android-auto-and-carplay).
4. In **Settings → Audio → Android Auto**, leave **Assistant microphone → Car** to use the car microphone for the assistant. **Phone** changes the assistant only, not calls.

You can also leave **Wireless & USB** enabled and use the temporary USB switch below.

### Wired-only projection

For USB-only use, open **Settings → Connection**, select **USB only** and tap **Save changes**. This suppresses OAL wireless discovery and uses USB without erasing either protocol's saved connection choice, credentials or paired phones. Choose **CarPlay** or **Both** under **Phones** if you want to use an iPhone. Use the usual USB permissions, and unplug/reconnect an already attached phone when instructed.

OAL stops its automatic wireless projection discovery and pairing/bootstrap. The car's Wi-Fi remains available for internet, app updates and log uploads. Explicit diagnostic network experiments are separate. Turning wired-only off restores the saved normal connection choices; an active USB connection is left in place.

**This is not a promise to remove vehicle/OnStar prompts.** Those dialogs are controlled by the vehicle. It does not bypass the GM USB access prompts below or turn off Bluetooth phone calls. If a call is active, OAL blocks new wireless starts and asks you to finish retirement after the call rather than interrupt it.

### GM USB prompts — Android Auto and CarPlay

**Every USB connection shows two system access prompts, even if you check “Always open OpenAutoLink” or save the choice. Tap OK on both prompts each time.** This applies to both **USB Android Auto** and **USB CarPlay** on GM head units. It is a longstanding GM infotainment bug; **OAL cannot fix or bypass it**.

<p align="center">
  <img src="docs/screenshots/GM-USB-Access-Prompt.jpg" alt="GM USB access dialog asking to allow OpenAutoLink to access an iPhone, with Always open OpenAutoLink already checked and OK and Cancel buttons" width="720">
  <br><em>Example of one GM USB access prompt, shown for an iPhone with “Always open OpenAutoLink” already checked. Expect two prompts on every USB connection; USB Android Auto has the same limitation.</em>
</p>

These GM USB access prompts are separate from OAL's **Switch / Stay here** choice, the iPhone's **Trust** prompt and CarPlay's local VPN consent. This warning is for GM wired connections, not wireless projection.

### Temporary USB switch between phones

For example, choose **Both** and **Wireless & USB**, then attach an iPhone cable while Android Auto is running. Using CarPlay over USB does not disable wireless Android Auto or change your saved settings.

- Plug in an Android phone or iPhone while projection is connected or connecting. OAL offers **Switch / Stay here** before starting USB setup or stopping the current projection.
- **Stay here** (or dismissing the prompt) leaves the current projection alone. Replug the phone to offer it again.
- **Switch** attempts to stop the current receiver, then starts the attached phone over USB. Accept the applicable system permission/Trust prompts.
- The selection lasts for that cable connection only. Unplugging returns OAL to its saved normal connection policy; it does not rewrite either mode. Wireless reconnection still depends on the phone and vehicle.
- If stopping the old projection fails, use **Retry USB** or **Dismiss**. Dismiss hides the guidance; it does not bypass an incomplete shutdown.

This handoff is implemented for both phone protocols; successful end-to-end switching in the vehicle is still being validated.

### Android Auto video quality

[Watch the video settings walkthrough](docs/settings-walkthroughs.md#video-quality).

If text or maps look soft, try **1440p** as the recommended manual quality setting: in **OAL → Settings → Video → Android Auto**, turn **Auto (Recommended)** off so it reads **Manual**, select **Video Codec → H.265 / HEVC**, then **AA Resolution → 1440p (2560×1440)** and tap **Save changes**, then reconnect your phone (wireless reconnects automatically; for USB, unplug and reconnect). Keep **GAL / PDK protocol version → 6.0** for the verified modern HEVC path.

**4K (3840×2160)** is an optional higher-detail setting if your phone and head-unit decoder support it. It costs more bandwidth and processing; return to 1440p if it stutters or fails to connect. Auto chooses a supported resolution. These codec controls apply to Android Auto, not CarPlay.

## CarPlay setup

Keep the vehicle parked while configuring. Disconnect the iPhone from any other OAL receiver before connecting it to the car.

### USB

1. Install OAL with your own [authorized authentication files](docs/carplay-private-mfi-assets.md).
2. **Unpair the iPhone from the car and leave car Bluetooth disconnected.** USB CarPlay does not need Bluetooth pairing or car Wi-Fi settings.
3. In **Settings → Connection**, choose **CarPlay** or **Both**, and tap **Save changes**. Choose **USB only** first if you want to disable wireless for both phone types. Unplug first if already connected, then connect a data-capable USB cable.
4. [Tap **OK** on both GM USB prompts](#gm-usb-prompts--android-auto-and-carplay) on every connection. Accept OAL’s local VPN consent when requested and approve **Trust** on the unlocked iPhone if asked. Another active VPN can conflict with USB CarPlay.
5. Select **OpenAutoLink** in the vehicle’s **Audio** app for music and navigation.
6. In **Settings → Audio → CarPlay → CarPlay calls**, leave **Call handling → CarPlay** (Recommended) and **Extra car ringtone → Off**.
7. Tap **Set up calls**, allow Android’s phone permission, turn on **OpenAutoLink** in **Calling accounts**, then return to OAL. **Setup → Ready** updates automatically. This is a one-time setup; no Save or Inspect step is needed.
8. Allow microphone access for calls and button-initiated Siri. If Audio shows **Enable microphone**, tap it. If it then asks to reconnect, reconnect USB after the call ends. Test a call and Siri while parked.

> [!WARNING]
> For the **unpaired USB** setup, keep the iPhone disconnected from car Bluetooth. Use one native call handler at a time. If music pauses repeatedly with a paired iPhone, see [audio troubleshooting](docs/troubleshooting.md#carplay-keeps-pausing).

**CarPlay calls:** Incoming calls support the car’s native call display and steering-wheel controls. Outgoing calls currently don’t appear there because of limitations in the Android Automotive integration available to OpenAutoLink. Use the CarPlay screen to control outgoing calls; call audio and the cabin microphone still work.

**Already set up?** Your call-handler choice and Android approval are retained across reconnects. A handler change during a call applies to the next call without ending the current one. There is no diagnostic Arm or Apply step for normal calls or Siri.

**Need to keep the iPhone paired?** Select **Call handling → Car Bluetooth** and follow the [Bluetooth calls setup](docs/phone-calls.md#alternative--car-bluetooth-calls). Keep **Phone calls on** and **Media audio off** for the iPhone if you want music and navigation through CarPlay. Bluetooth calls do not require OAL calling-account approval.

### Wireless CarPlay

For hotspot port conflicts, see [Wireless port profiles](#wireless-port-profiles).

![Wireless CarPlay: enter the hotspot name and password, then the head unit’s Bluetooth MAC](docs/screenshots/settings/carplay-wireless.gif)

While parked, pair your iPhone in the car’s **Bluetooth settings**. In **Settings → Connection**, choose **CarPlay** or **Both**, then **Wireless & USB**. Under **What you need**, enter the hotspot details and any required head unit Bluetooth MAC, then tap **Save changes**. Keep Bluetooth and Wi-Fi on. The iPhone normally joins the hotspot automatically during setup. Approve CarPlay on the iPhone if asked. Use **Advanced connection settings** only for authentication, recovery, or a custom network.

OAL remembers trust for multiple iPhones, but only one phone projects at a time. There’s no iPhone to select in OAL Settings. [**Switch phone**](#connection-choices) is an optional parked action, not a setup step.

**Wireless CarPlay support is still early.** If wireless is unreliable on your setup, use [wired USB CarPlay](#usb-1) and check the [release notes](https://github.com/mossyhub/openautolink/releases) for updates.

> [!WARNING]
> **Music can pause repeatedly on some wireless CarPlay setups.** On the car hotspot, choose **Bluetooth media fallback** under **Settings → Audio → CarPlay → Car hotspot audio**, and **Car Bluetooth** under **CarPlay calls → Call handling**. Enable **Media audio** and **Phone calls** for the iPhone in the vehicle’s Bluetooth settings. Select **Bluetooth** in vehicle Audio, then tap **Save changes** in OAL and let CarPlay reconnect while parked.
>
> CarPlay stays on screen, but the car handles sound and calls over Bluetooth instead of CarPlay’s separate audio channels. For separate channels, use [wired USB CarPlay](#usb-1) with the iPhone unpaired from the vehicle’s Bluetooth. This is a workaround, not a fix for the pauses.

![Illustrated walkthrough: choose Bluetooth media fallback and Car Bluetooth, or switch to USB CarPlay](docs/screenshots/settings/wireless-carplay-audio.gif)

[Step-by-step wireless CarPlay audio setup](docs/settings-walkthroughs.md#wireless-carplay-audio).

Automatic switching and hotspot join can vary by phone and vehicle. If Android Auto doesn’t start after a parked switch, use **Connect Android Auto** when offered. Use a data cable if wireless is unavailable. See the [network guide](docs/carplay-network-contract.md) for advanced setup.

### Driving restrictions

**Always in Park** is the only setting for this behavior. It is under **Settings → Input → Driving restrictions**, applies to both Android Auto and CarPlay, and defaults **OFF**.

Leave it off for normal operation: OAL forwards real vehicle state. Android Auto retains its normal driving restrictions, and CarPlay unlocks eligible main-screen keyboard/list UI only from fresh, valid Park information. Missing, stale or non-Park gear remains restricted. Turn it on only while safely parked to report synthetic Park state to Android Auto and CarPlay; this disables their driving restrictions. Android Auto applies the change immediately. CarPlay freezes it at the next phone connection, so reconnect after changing it. Actual vehicle data, secondary displays and video permissions are unchanged. See the [policy and validation limits](docs/carplay-driving-restriction-policy.md).

### Video and display controls

- New CarPlay settings default to **Automatic** resolution targeting a decoder-qualified **1440p-class** image and **Codec → Automatic (H.264 + qualified HEVC)**, with qualified lower-detail fallbacks. Saved video choices are retained. If you choose manual settings, open **OAL → Settings → Video → CarPlay**, select **Manual** under **Resolution / detail**, then choose **1440p** (recommended) or try **4K** if supported. **Fit to window (standard detail tiers)** keeps the selected detail tier at the available window aspect without stretching; custom resolutions retain their chosen aspect ratio. Tap **Save changes**, then reconnect your phone. Wireless reconnects automatically; for USB, unplug and reconnect.
- **Codec → Automatic (H.264 + qualified HEVC)** is the default for new CarPlay settings. If you choose manual video settings, we recommend this codec setting with **1440p** for the best balance of detail and performance. It offers HEVC only when the exact size/rate qualifies and retains H.264; it does **not** force the iPhone to use HEVC or change your resolution. Existing saved H.264 choices are preserved, so users with saved H.264 settings should select Automatic explicitly. If connection fails, select **H.264**, tap **Save changes**, then reconnect your phone (for USB, unplug and reconnect; wireless reconnects automatically). 4K adds bandwidth and processing demand; return to 1440p if it stutters.
- If a curved screen clips CarPlay controls, see [Screen mode and fullscreen controls](#screen-mode-and-fullscreen-controls).
- Available resolutions and frame rates depend on the phone and head unit. A frame-rate setting is a limit, not a guarantee. Safe-area calibration and system-bars-visible layouts still need broader vehicle testing.

### Authentication and source builds

Public GitHub APKs and ordinary source builds omit the CarPlay authentication files and require your own compatible, authorized pair. OAL is **not an Apple-certified CarPlay product**. Bundled files are extractable; never publish authentication files or signing keys. See [CarPlay authentication](docs/carplay-private-mfi-assets.md) for the exact file formats and authorization limits.

## Screen mode and fullscreen controls

Open **Settings → Display** from the floating OAL button. New installations start with **System UI visible**. Existing saved choices take priority. In **Fullscreen**, swipe down from the top of the screen to see the GM bar again. [Watch the screen-mode gesture](docs/settings-walkthroughs.md#screen-mode-and-the-gm-bar).

<details>
<summary>Android Auto: Edit control area</summary>

If controls are clipped in **Fullscreen**, open **Display → Keep controls visible → Edit control area**. Drag the affected edges inward. Tap **Done**, then **Save changes**. USB: unplug and reconnect. This is separate from **Video fit** and DPI.

![Android Auto fullscreen: open Edit control area, drag an edge, tap Done and save](docs/screenshots/settings/android-auto-control-area.gif)

</details>

<details>
<summary>CarPlay: Calibrate safe controls</summary>

If CarPlay controls are clipped in **Fullscreen**, scroll to **Display → CarPlay → CarPlay safe area → Calibrate safe controls**. Drag the affected edges inward. Tap **Done**, then **Save changes**. USB: unplug and reconnect. Backgrounds may extend past the safe rectangle.

![CarPlay fullscreen: open Calibrate safe controls, drag an edge, tap Done and save](docs/screenshots/settings/carplay-safe-controls.gif)

</details>

## Audio and call settings

Open **Settings → Audio**. **Android Auto**, **CarPlay**, and **Shared** controls are grouped separately. Audio and call choices save automatically, separately from Connection, Video and Display changes.

[Watch the microphone, calls and vehicle Audio walkthrough](docs/settings-walkthroughs.md#audio-and-calls).

| Setting | What it changes |
|---|---|
| **Android Auto → Assistant microphone → Car / Phone** | Assistant input only. Car is the default; saved Phone choices are kept. Applies to the next microphone stream. Calls use Car Bluetooth. |
| **CarPlay → Calls and Siri → Car microphone** | Normal CarPlay microphone input. Allow microphone access if prompted. |
| **CarPlay → Car hotspot audio → CarPlay audio / Bluetooth media fallback** | Car-hotspot CarPlay only. CarPlay audio is the default and keeps separate audio channels. The fallback turns CarPlay audio and its microphone off. Applies on the next CarPlay connection. |
| **CarPlay → CarPlay calls → Call handling → CarPlay / Car Bluetooth** | Calls only. Use CarPlay for unpaired USB; use Car Bluetooth when the paired iPhone routes calls through the vehicle. It does not change music or navigation routing. |
| **CarPlay calls → Extra car ringtone** | Adds a vehicle ringtone alongside CarPlay. Off by default. |
| **Android Auto · Volume offsets** (**Media**, **Navigation**, **Assistant / Speech**) | Separate Android Auto volume adjustments; 0 is the default. Applies at the next Android Auto connection, not to CarPlay. |

**Android call settings** and **Android sound settings** are optional system shortcuts, not extra setup steps. See [calls and microphones](docs/phone-calls.md) for call setup and help.

![Animated guide to the Android Auto, CarPlay and Shared audio settings](docs/screenshots/settings/audio-and-calls.gif)

### Play phone media from vehicle Audio

1. Connect Android Auto or CarPlay.
2. In the vehicle’s **Audio** app, select **OpenAutoLink**. The shortcut **Settings → Audio → Shared → Open OpenAutoLink in vehicle Audio** opens that view on supported cars; otherwise open Audio manually.
3. If a browse view appears, choose **Phone audio → Connected phone**. Choose music apps, playlists and tracks in Android Auto or CarPlay.
4. Use the vehicle’s Play/Pause and track controls or the projected music app. Selecting the source may start playback automatically.

**No phone connected?** Connect a phone normally, then reopen the source if needed. Opening Audio does not start projection. Selecting a media source does not change call handling.

**Returning from FM or another source?** Select OpenAutoLink and press the vehicle’s normal **Play** control if needed. There is no separate Resume audio button; automatic resume varies by vehicle. See [audio troubleshooting](docs/troubleshooting.md#carplay-is-silent-after-returning-from-fm-or-another-source).

**No sound?** Check that OpenAutoLink is selected and raise the vehicle’s media volume. For repeated USB CarPlay pauses, disconnect car Bluetooth. Leave diagnostic recovery and microphone overrides off for normal use.

### What Save changes does

**Save changes** is available on Audio and the other Settings tabs. It saves pending settings before reconnecting; audio/call choices also autosave as you change them. On an **actual USB connection**, saving leaves the current projection running and shows **Saved. Unplug and reconnect USB to apply.** Physically unplug/reconnect to negotiate the saved changes; saving alone does not restart the session. Temporary USB connections follow the same rule even if the saved normal mode is Wireless. Wireless reconnects automatically when safe; during a call, OAL instead shows **Saved. Reconnect after the call to apply.**

## Adjust text, icons and UI size

Configure these while parked in **OAL → Settings → Display**. Android Auto and CarPlay have separate scaling controls; changing one does not change the other. Tap **Save changes** after adjusting them, then reconnect your phone to apply the settings to the next projection session. Wireless reconnects automatically; for USB, unplug and reconnect.

[Watch the text and icon size walkthrough](docs/settings-walkthroughs.md#text-and-icon-size).

### Android Auto — DPI scaling

Under **Android Auto → AA Display Density (DPI)**:

- Leave **Auto DPI** on for sizing based on the available projection area and the head unit's display density. It accounts for fullscreen versus system-UI-visible layouts and the negotiated video size.
- For manual control, turn **Auto DPI** off. If **Layout Width Target** is shown, select **Off** too so it does not override the DPI slider.
- Adjust **DPI**: **lower DPI** gives smaller text/icons and more content; **higher DPI** gives larger text/icons and less content at the same video resolution. DPI can also change Android Auto's card and panel layout.
- With automatic video negotiation, **Layout Width Target** offers **Compact**, **Normal** and **Wide** presets to keep a consistent logical layout width across resolution tiers. This is an alternative to choosing a fixed manual DPI.

### CarPlay — UI scaling

Under **CarPlay → CarPlay UI scale**:

- Leave **Auto sizing** on to estimate physical size from the next session's projection area and available display measurements. When measurements are unavailable or unreliable, Auto uses the saved reference calibration and viewport fit instead; this fallback is not a measured panel size.
- Turn **Auto sizing** off to unlock **Manual UI size**. Select **Show exact calibration** to enter an integer in **UI calibration (mm)**; exact entry starts collapsed and shares the same pending setting as the slider.
- Move the slider **left toward Smaller UI** to request smaller text/icons and more content, or **right toward Larger UI** to request larger text/icons and less content. The iPhone chooses the final layout and may apply steps or limits; check actual control size while parked.
- **Manual calibration** spans **100–400 mm**. A wider advertised physical width requests smaller UI; a smaller width requests larger UI. This is CarPlay calibration metadata, **not Android Auto DPI** or video resolution. The extended range introduced in 0.1.551 was reverted after black-screen reports; saved values outside this range return to the 200 mm baseline. Valid saved calibrations are preserved.

- **Last frozen offer** shows **Offered locally** or **Ended**, its basis and offered millimeters, separately from the **Next session** draft. Check the resulting layout on the iPhone’s next connection.
- Under **CarPlay status bar**, choose **Automatic**, **Bottom** or **Driver side** for the next connection. Placement does not change text/icon density.
- Use **Save changes**. Wireless reconnects automatically when safe; USB requires unplugging and reconnecting.

**UI scale is not video resolution.** Use **Video** settings for image detail and **Fit to window** for CarPlay's standard-tier canvas fit. Use **Display → Calibrate safe controls** to move CarPlay controls away from curved screen edges; changing UI size does not replace safe-area calibration. Neither protocol's scaling control changes the vehicle's native apps or OAL's own settings UI.

## Keep incoming and active calls in Android Auto or CarPlay on GM

To keep GM’s native Phone app from covering projection, open **Phone → Settings** in the vehicle:

1. Turn **Active Call OFF** (“Show active call view when answering call”).
2. Turn **Privacy ON** (“Only show call alerts in cluster”).

These change the call display, not the audio route. Android Auto still needs Bluetooth **Phone calls** enabled. Recommended USB CarPlay uses **Call handling → CarPlay** with the iPhone unpaired from car Bluetooth and one-time OAL call approval.

- The cluster may show **Unknown** or a phone number even when CarPlay shows the contact’s name.
- Native controls vary by vehicle; outgoing, held and conference-call integration is not supported by OAL’s native CarPlay call integration.

See the [call guide](docs/phone-calls.md) for setup and help.

## Vehicle compatibility

Android Auto community reports are linked below. Compatibility varies with vehicle software, phone and connection mode.

| Vehicle | AAOS | Android Auto reports |
|---|---:|---|
| 2024 Chevrolet Blazer EV | 12L | Maintainer daily driver |
| 2025–2026 Chevrolet Equinox EV | 14 reported | [Successful owner report](https://xdaforums.com/t/open-source-openautolink-wireless-android-auto-bridge-for-aaos-gm-evs.4785192/post-90708465), alongside earlier build/setup issue reports |
| 2027 Chevrolet Bolt | — | [Independent demonstration](https://www.youtube.com/watch?v=xEYOxJroplQ) and [owner report](https://www.chevybolt.org/threads/openautolink-the-cheapest-way-to-get-andriod-auto-on-the-27-bolt.63027/) |
| Other GM AAOS EVs | Varies | Additional owner reports welcome |
| Non-GM AAOS | Varies | Additional owner reports welcome; platform integration varies |

See [compatibility notes](docs/compatibility.md) for vehicle-specific information.

## Demonstrations

### Apple CarPlay

CarPlay Dashboard combines navigation and playback controls on the Blazer EV's wide display.

<p align="center">
  <img src="docs/screenshots/CarPlay-Dashboard-Fullscreen.jpg" alt="Apple CarPlay Dashboard in fullscreen mode on a Chevrolet Blazer EV" width="720">
  <br><em>Fullscreen CarPlay, with the vehicle's top system bar hidden.</em>
</p>

<p align="center">
  <img src="docs/screenshots/CarPlay-Dashboard-System-UI.jpg" alt="Apple CarPlay Dashboard with the Chevrolet Blazer EV's top system bar visible" width="720">
  <br><em>CarPlay with the vehicle's top system bar visible. Climate controls remain accessible below in both views.</em>
</p>

### Android Auto

<p align="center">
  <img src="docs/screenshots/AA-Streaming-Screenshot.jpg" alt="Android Auto streaming wirelessly on a 2024 Chevrolet Blazer EV" width="720">
  <br><em>Android Auto on the Blazer EV.</em>
</p>

<p align="center">
  <img src="docs/screenshots/AA-EV-Battery-Maps.jpg" alt="Google Maps showing vehicle battery data through OpenAutoLink" width="720">
  <br><em>Real vehicle battery data forwarded into Android Auto's Google Maps.</em>
</p>

[![Android Auto on a 2027 Chevrolet Bolt](https://img.youtube.com/vi/xEYOxJroplQ/0.jpg)](https://www.youtube.com/watch?v=xEYOxJroplQ)

## Microphone permission and privacy

**Why does OAL ask to “record audio”?** Android uses that permission wording for any microphone access—even live passthrough. OAL needs it to pass the car's microphone to your phone through CarPlay or Android Auto for supported voice features.

**OAL does not save microphone recordings or upload microphone audio to the developer or any external server.** Audio is passed live to your connected phone, not kept as a recording. Your phone handles voice services under its own privacy settings.

Optional diagnostic-log uploads and EV-profile downloads are separate; see the [privacy policy](docs/privacy-policy.md).

## Diagnostics and useful test reports

[Watch where to find diagnostics, log upload and driver-display recovery](docs/settings-walkthroughs.md#troubleshooting-settings).

For a silent car microphone, first check [call setup and microphone permission](docs/phone-calls.md). If the problem continues, **Diagnostics → Microphone** offers parked local capture tests and retains up to 12 numeric comparisons for manual log upload. It never saves microphone audio. These advanced tests are optional, not part of normal setup. See the [microphone diagnostic guide](docs/microphone-diagnostic.md).

**Diagnostics → Media integration** offers read-only media comparisons and an explicitly chosen local **Save media-host APK ZIP** export. The latter saves only the fixed media host’s public APK files, not private app data; it is unencrypted and may contain vendor IP, grants no redistribution rights, and is never included in log uploads. Bounded media-history receipts can remain available for authorized manual log ZIPs even with File Logging Off.

Enable OAL file logging **before** reproducing a problem, then use the configured log-upload control. The car app uploads **only its own logs**, not logs from the phone. Consecutive uploads can contain overlapping sessions.

Include:

- Vehicle/model year, AAOS version and exact OAL build.
- Phone model, Android Auto or iOS version, and the chosen protocol/transport.
- Approximate attempt time, configuration changes and what appeared on both screens.
- Whether Wi-Fi joined, projection rendered, touch worked and audio was audible—these are separate outcomes.
- For cluster issues, the navigation app and what appeared on the cluster/media display.

Never post passwords, accessory credentials, upload invitation tokens or account emails. Logs/screenshots may contain private identifiers, location or media; use the configured private upload route rather than a public raw dump. See [Troubleshooting](docs/troubleshooting.md) and [Privacy policy](docs/privacy-policy.md).

## Documentation and development

User guides:

- [Animated OpenAutoLink settings walkthroughs](docs/settings-walkthroughs.md)
- [Create your AAB on the website](docs/build-aab.md) and [Internal Test installation on GM](docs/install-gm.md)
- [Desktop AAB builder preview](docs/desktop-builder.md) (downloads not yet available)
- [Wireless Android Auto](docs/wireless-wpp.md)
- [Compatibility](docs/compatibility.md), [EV range estimates](docs/ev-range.md) and [phone calls](docs/phone-calls.md)
- [Troubleshooting](docs/troubleshooting.md), [CarPlay source-return recovery](docs/carplay-source-return-recovery.md) and [privacy policy](docs/privacy-policy.md)

Developer guides:

- [Architecture](docs/architecture.md)
- [Advanced Docker build fallback](docs/manual-build.md)
- [CarPlay authentication/build policy](docs/carplay-private-mfi-assets.md)
- [Connection modes and USB switching](docs/usb-hotplug-independent-protocol-modes.md)
- [CarPlay networking](docs/carplay-network-contract.md), [display sizing](docs/carplay-window-safe-area-contract.md) and [cluster integration](docs/carplay-cluster-metadata-handoff.md)

## Contributing and support

Use [GitHub issues](https://github.com/mossyhub/openautolink/issues) for reproducible defects and [XDA](https://xdaforums.com/t/open-source-openautolink-wireless-android-auto-bridge-for-aaos-gm-evs.4785192/) for setup and owner reports. Include exact builds, reproduction steps and logs.

Reports from Polestar and other non-GM AAOS vehicles are especially welcome, from both Android and iPhone owners. Follow the [build and installation guidance](#car-app-on-a-locked-gm-vehicle). Public GitHub builds omit private CarPlay authentication assets; see the build policy before choosing that installation route.

## Acknowledgments

- Adam Harlow — native GM Audio discovery/browsing and background-media work that informed this integration.
- [opencardev/aasdk](https://github.com/opencardev/aasdk) — Android Auto protocol library; the OAL fork adds navigation and EV energy-model extensions.
- [LIVI](https://github.com/f-io/LIVI) by Lasse Heitgres ([f-io](https://github.com/f-io)) — original CarPlay protocol work underlying the Kotlin receiver adapted through xcertplay and DiPlay. Based on LIVI by Lasse Heitgres (https://github.com/f-io/LIVI)
- [shilapi/xcertplay](https://github.com/shilapi/xcertplay) and [shihabal3amri/DiPlay](https://github.com/shihabal3amri/DiPlay) — the Kotlin CarPlay receiver source/reference adapted for OAL. Credit belongs to each project in that lineage; see [CarPlay attribution notices](NOTICE), retained source notices, and the private authentication policy.
- [metheos/carlink_native](https://github.com/metheos/carlink_native), [lvalen91/Carlink](https://github.com/lvalen91/Carlink), and the [XDA Carlink thread](https://xdaforums.com/t/carlink.4774308/) — proof-of-concept inspiration and technical collaboration.
- [opencardev/openauto](https://github.com/opencardev/openauto) — head-unit architecture reference.
- [nisargjhaveri/WirelessAndroidAutoDongle](https://github.com/nisargjhaveri/WirelessAndroidAutoDongle) — Bluetooth/Wi-Fi bootstrap reference.
- [andreknieriem/open-headunit](https://github.com/andreknieriem/open-headunit) — receiver/protocol reference.

In the car app, open **Settings → Connection → Credits & legal notices** for the CarPlay attribution.

## License

OpenAutoLink is licensed under the [GNU General Public License v3.0](LICENSE). Retain the attribution and license notices for included/adapted components. Source availability does not confer rights to redistribute private accessory authentication assets.
