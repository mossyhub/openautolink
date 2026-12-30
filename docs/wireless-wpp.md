# Wireless WPP setup

OpenAutoLink uses Bluetooth to start Android Auto’s wireless connection (Wi-Fi Projection Protocol, or WPP). Android Auto then joins the car hotspot and connects to the car app. You don’t need to join the hotspot manually on your phone.

[Watch the wireless Android Auto setup animation](settings-walkthroughs.md#wireless-android-auto).

## Upgrade from OpenAutoLink Companion

**Update OpenAutoLink on the car to 0.1.620 or newer first. Then uninstall OpenAutoLink Companion from the Android phone. Keep Android Auto installed.** The update preserves the car app’s saved hotspot name (SSID), passphrase and BSSID, so you only need to edit them if they are missing or the hotspot changed. Leave **Wi-Fi passphrase** blank to keep the saved passphrase.

## Requirements

- Android Auto 17.4 or newer, with Wi-Fi and Bluetooth on.
- Android phone paired to the vehicle over Bluetooth, with **Phone calls** enabled.
- A car hotspot that lets the phone reach OpenAutoLink on the head unit. Some hotspots do not allow this; use [USB Android Auto](../README.md#usb) if yours does not.
- The hotspot’s network name, passphrase and BSSID. No paid vehicle data plan is required for local projection.

## Fresh setup

1. Install the car app through the [supported installation path](../README.md#installation) and turn on the car hotspot. Pair the phone to the car over Bluetooth. Keep **Phone calls** on; you can turn **Media audio** off if the car’s Bluetooth player competes with Android Auto.
2. In **Settings → Connection**, choose **Android Auto** or **Both** under **Phones**, then choose **Wireless & USB** under **How to connect**.
3. Under **What you need → Wireless network**, enter **Network name (SSID)**, **Wi-Fi passphrase**, and **Car Wi-Fi BSSID**. The BSSID is the hotspot’s Wi-Fi MAC, not the car’s Bluetooth MAC or the phone’s address.
4. Tap **Save changes** and approve Android Auto on the phone if asked.

### Find the hotspot’s BSSID

If the car does not show the BSSID, use a Wi-Fi analyzer to find it by the hotspot’s network name. You do not need to join the hotspot to scan for it. Use the BSSID of the car hotspot, not your home network or the phone’s hotspot. Enter six colon-separated hex pairs, such as `02:11:22:33:44:55`. `00:00:00:00:00:00` and `ff:ff:ff:ff:ff:ff` are invalid. OpenAutoLink will not advertise wireless Android Auto with a missing or invalid BSSID.

## Saved Wi-Fi profile and internet behavior

- If the car hotspot has internet, a normal saved profile may let the phone use it for internet as well as projection.
- If the hotspot has no internet or the phone keeps switching between duplicate network entries, forget the manually saved copy on the phone and let Android Auto join the hotspot itself. This does not change the hotspot details saved in OAL on the car.

Android decides whether cellular or another Wi-Fi network stays available for internet while projecting. This depends on the phone’s concurrent Wi-Fi support.

## Multiple phones

While parked, tap the **floating OAL button → Switch phone**. This ends the current projection and opens the car’s **Phones / Devices** screen. Connect the phone you want and return to OAL if needed. The action is not shown in USB-only mode or during wired projection. The paired iPhone saved for wireless CarPlay does not select the Android Auto phone. [Watch the phone switching animation](settings-walkthroughs.md#switch-phones).

## Quick diagnosis

### Nothing happens after saving Wireless & USB

- Check that the hotspot is on, the **Network name (SSID)** and **Wi-Fi passphrase** match, and **Car Wi-Fi BSSID** is the hotspot’s Wi-Fi MAC in the required format.
- Check that Bluetooth **Phone calls** is enabled. If the phone does not discover Android Auto after the update, forget the Bluetooth pairing on both the phone and car, then pair them again.

### Phone joins Wi-Fi but projection does not start

- In **Connection → Advanced connection settings → Android Auto**, confirm **Android Auto network interface** serves the hotspot. On GM EVs this is commonly `ap_br_swlan0`; use the interface that actually serves your hotspot. OAL does not try other interfaces automatically.
- **GM AAOS 3.7** tries TCP `5000, 5001, 6030, 30515` on the selected WPP interface. These ports received IPv4 test traffic. Android Auto projection still needs vehicle testing.
- Check [Wireless port profile](../README.md#wireless-port-profiles) under **Advanced connection settings**. The Custom **Wireless (WPP)** field accepts a single port, an ordered list with inclusive ranges, or `0` alone for OS allocation. Android Auto skips busy fixed ports and temporarily holds recently offered ports to prevent a late connection from reaching a different attempt. With a short Custom WPP list, wait for the previous offer to expire before retrying or add more allowed ports.
- Leave **Hotspot frequency in MHz (optional)** blank unless troubleshooting shows a channel mismatch.
- If the phone still cannot connect, select **USB only**, tap **Save changes**, and follow [USB Android Auto setup](../README.md#usb). This leaves your saved hotspot settings in place.

See [Troubleshooting](troubleshooting.md) for other connection symptoms.
