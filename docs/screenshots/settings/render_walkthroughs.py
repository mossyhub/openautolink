#!/usr/bin/env python3
"""Render illustrated settings walkthroughs; run with `uv run --with pillow python …`."""
from dataclasses import dataclass
from pathlib import Path
from PIL import GifImagePlugin, Image, ImageChops, ImageDraw, ImageFont

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
SOURCE = ROOT / 'app/src/main/java/com/openautolink/app/ui'


@dataclass(frozen=True)
class Step:
    page: str
    group: str
    rows: tuple[str, ...]
    target: int
    instruction: str
    motion: str = 'tap'
    example_values: tuple[str, ...] = ()


def S(page, group, rows, target, instruction, motion='tap'):
    return Step(page, group, tuple(rows.split('|')) if isinstance(rows, str) else tuple(rows), target, instruction, motion)


def fields(group, labels, values, active, caption):
    assert 0 <= active < len(labels) == len(values) <= 3
    return Step('Connection', group, labels, active, caption, 'entry', values)


SSID_LABELS = ('Network name (SSID)', 'Wi-Fi passphrase')
SSID_VALUES = ('ExampleCarWiFi', '************')
WIFI_GROUP = 'What you need · Wireless network'
SSID_STEP = 'Copy the network name from the car’s Wi-Fi hotspot settings. Use your car’s SSID, not this example.'
PASSPHRASE_STEP = 'Enter the car hotspot’s Wi-Fi password. It’s case-sensitive and shown masked here. Don’t use your phone PIN.'


# Settings labels are checked against the owning production source below. Steps are
# focused illustrations of a section (not screenshots or demonstrations of phone acceptance).
GUIDES = {
    'connection-choices': ('Choose your connection mode', (
        S('Connection', 'Phones', 'Android Auto|CarPlay|Both', 2, 'Choose which phone types OAL may use. Both is shown as an example.'),
        S('Connection', 'How to connect', 'Wireless & USB|USB only', 0, 'Choose Wireless & USB to allow wireless without losing the ability to connect by USB.'),
        S('Connection', 'At startup · Wireless & USB', 'Connect automatically|Ask which phone to use', 1, 'With Both and Wireless & USB, optionally ask which protocol to use at startup. This choice is not shown in USB only.'),
        S('Connection', 'How to connect', 'Wireless & USB|USB only', 1, 'For a wired-only setup instead, select USB only. This disables wireless without erasing wireless setup.'),
        S('Connection', 'Apply the setup', 'Save changes', 0, 'Save your choice. Connect a data cable for USB; if already connected over USB, unplug and reconnect.'),
    )),
    'android-auto-wireless': ('Wireless Android Auto', (
        S('Connection', 'How to connect', 'Wireless & USB|USB only', 0, 'Pair the Android phone first. Under Phones choose Android Auto or Both, then Wireless & USB.'),
        fields(WIFI_GROUP, SSID_LABELS + ('Car Wi-Fi BSSID',), SSID_VALUES + ('02:11:22:33:44:55',), 0, SSID_STEP),
        fields(WIFI_GROUP, SSID_LABELS + ('Car Wi-Fi BSSID',), SSID_VALUES + ('02:11:22:33:44:55',), 1, PASSPHRASE_STEP),
        fields(WIFI_GROUP, SSID_LABELS + ('Car Wi-Fi BSSID',), SSID_VALUES + ('02:11:22:33:44:55',), 2,
               'Use the hotspot’s Wi-Fi AP MAC (BSSID). Check the car hotspot details or scan for its SSID. This is not a Bluetooth address.'),
        S('Connection', 'Apply the setup', 'Save changes', 0, 'Save and approve Android Auto if asked. The phone joins the hotspot automatically during the Bluetooth handoff.'),
    )),
    'carplay-wireless': ('Wireless CarPlay', (
        S('Connection', 'Phones', 'Android Auto|CarPlay|Both', 1, 'While parked, pair the iPhone with the car over Bluetooth. Keep Bluetooth and Wi-Fi on.'),
        S('Connection', 'How to connect', 'Wireless & USB|USB only', 0, 'Select CarPlay or Both, then Wireless & USB.'),
        fields(WIFI_GROUP, SSID_LABELS, SSID_VALUES, 0, SSID_STEP),
        fields(WIFI_GROUP, SSID_LABELS, SSID_VALUES, 1, PASSPHRASE_STEP),
        fields('What you need · CarPlay', ('Head unit Bluetooth MAC (required)',), ('02:AA:BB:CC:DD:EE',), 0,
               'Use the car head unit’s Bluetooth MAC from its Bluetooth info. Don’t enter the Wi-Fi BSSID or the iPhone’s Bluetooth MAC.'),
        S('Connection', 'Apply the setup', 'Save changes', 0, 'Save and approve CarPlay if asked. The iPhone normally joins automatically. If that fails, see the wireless troubleshooting guide.'),
    )),
    'display-mode': ('Screen mode and the GM bar', (
        S('Display', 'Shared', 'System UI visible|Fullscreen', 0, 'New installations start with System UI visible. Existing saved choices take priority.'),
        S('Display', 'Shared', 'System UI visible|Fullscreen', 1, 'Choose Fullscreen only if you want to hide system bars. Screen mode changes immediately.'),
        S('Display', 'GM bar gesture', (), -1, 'In Fullscreen, swipe down from the top of the screen to show the GM bar again.', 'swipe'),
    )),
    'android-auto-control-area': ('Fullscreen Android Auto controls', (
        S('Display', 'Shared', 'System UI visible|Fullscreen', 1, 'If you use Fullscreen and Android Auto controls are clipped, set a main-screen control area.'),
        S('Display', 'Keep controls visible · Android Auto', 'Edit control area', 0, 'Open Edit control area. This is not the Video fit control and does not change video resolution.'),
        S('Display', 'Main control area', (), -1, 'Drag the edges inward where controls are clipped. Tap Done to keep your draft.', 'edges'),
        S('Display', 'Apply the draft', 'Save changes', 0, 'Save. Wireless reconnects when safe. USB: unplug and reconnect. Verify the controls while parked.'),
    )),
    'carplay-safe-controls': ('Fullscreen CarPlay controls', (
        S('Display', 'Shared', 'System UI visible|Fullscreen', 1, 'Use System UI visible if you prefer the GM bar. If Fullscreen clips CarPlay controls, use the separate CarPlay editor.'),
        S('Display', 'CarPlay · CarPlay safe area', 'Calibrate safe controls', 0, 'Scroll to CarPlay and tap Calibrate safe controls, not Android Auto’s Edit control area.'),
        S('Display', 'CarPlay control area · 100 units = 1%', (), -1, 'Drag the edges inward as needed, then tap Done. The background may still extend past the safe area.', 'edges'),
        S('Display', 'Apply the draft', 'Save changes', 0, 'Save and reconnect to verify CarPlay. Wireless reconnects when safe. USB: unplug and reconnect.'),
    )),
    'video-quality': ('Video detail and codecs', (
        S('Video', 'Android Auto', 'Auto (Recommended)', 0, 'Start with Auto. If video looks soft, switch it off to enter Manual and try higher detail.'),
        S('Video', 'Android Auto · Video Codec', 'H.265 / HEVC', 0, 'For manual Android Auto at 1440p, choose H.265 / HEVC.'),
        S('Video', 'Android Auto · AA Resolution', '1080p (1920×1080)|1440p (2560×1440)', 1, 'Try 1440p if supported. Step down if the vehicle cannot sustain it.'),
        S('Video', 'CarPlay · Resolution / detail', 'Automatic|Manual|Fit to window (standard detail tiers)', 0, 'CarPlay defaults to Automatic. In Manual, 1440p and Fit to window are optional when qualified.'),
        S('Video', 'CarPlay · Codec', 'Automatic (H.264 + qualified HEVC)|H.264', 0, 'Leave Codec on Automatic; try H.264 if video fails. Higher tiers depend on the exact decoder and display.'),
        S('Video', 'Apply the draft', 'Save changes', 0, 'Save and reconnect. USB: unplug and reconnect. Resolution is not UI size.'),
    )),
    'ui-size': ('Text, icons and UI size', (
        S('Display', 'Android Auto · AA Display Density (DPI)', 'Auto DPI|Layout Width Target', 0, 'Leave Auto DPI on for automatic sizing. Layout Width Target is a separate layout option.'),
        S('Display', 'Android Auto · Manual DPI', 'Auto DPI|Layout Width Target', 1, 'For manual DPI, turn Auto DPI off and choose Off for Layout Width Target if shown. Higher DPI gives larger text and icons.'),
        S('Display', 'CarPlay · CarPlay UI scale', 'Auto sizing|Manual UI size|Show exact calibration', 0, 'Leave Auto sizing on, or turn it off to use Manual UI size. Drag toward Larger UI or Smaller UI; exact entry is optional.'),
        S('Display', 'CarPlay status bar', 'Automatic|Bottom|Driver side', 0, 'Status bar placement does not change text or icon size. Safe-area calibration is separate.'),
        S('Display', 'Apply the draft', 'Save changes', 0, 'Save and reconnect. USB: unplug and reconnect. Inspect the new phone layout while parked.'),
    )),
    'audio-and-calls': ('Microphones, calls and media', (
        S('Audio', 'Audio setup', 'Android Auto|CarPlay|Shared', 0, 'Android Auto has its own assistant mic and volume offsets. CarPlay has its own sound and calls. Shared includes vehicle Audio.', 'focus'),
        S('Audio', 'Android Auto · Assistant microphone', 'Assistant microphone|Volume offsets', 0, 'Car is the default. Choose Phone only for the assistant; Android Auto calls still use the car’s Bluetooth.'),
        S('Audio', 'CarPlay · CarPlay calls', 'Call handling|Extra car ringtone|Set up calls', 2, 'For recommended USB CarPlay, select CarPlay for Call handling. Leave Extra car ringtone off unless you need it.'),
        S('Audio', 'One-time Android approval', 'Set up calls|Calling accounts', 1, 'Allow phone permission, turn on OpenAutoLink in Android Calling accounts, and return. OAL updates Setup automatically.'),
        S('Audio', 'CarPlay · Calls and Siri', 'Car microphone', 0, 'Allow microphone access if prompted. These audio choices save automatically without the Connection or Display Save button.'),
        S('Audio', 'Shared', 'Open OpenAutoLink in vehicle Audio', 0, 'On supported cars this opens the native Audio view. Use the projected phone UI to choose what to play.'),
    )),
    'wireless-carplay-audio': ('Wireless CarPlay: music keeps pausing?', (
        S('Audio', 'CarPlay · Car hotspot audio', 'CarPlay audio|Bluetooth media fallback', 1, 'While parked, open Audio in OAL Settings. In the CarPlay section, tap Bluetooth media fallback under Car hotspot audio.'),
        S('Audio', 'CarPlay calls · Call handling', 'CarPlay|Car Bluetooth', 1, 'Under Call handling, tap Car Bluetooth. This is separate from the media route.'),
        S('Vehicle Bluetooth', 'iPhone Bluetooth profiles', 'Phone calls · On|Media audio · On', 1, 'In the car’s Bluetooth settings for the iPhone, enable both Phone calls and Media audio.'),
        S('Vehicle Audio', 'Audio source', 'Bluetooth|OpenAutoLink', 0, 'Select Bluetooth in the car’s Audio app. The vehicle handles sound without CarPlay’s separate audio channels.'),
        S('Audio', 'Apply the setup', 'Save changes', 0, 'Return to OAL, tap Save changes, and let CarPlay reconnect. The route takes effect on the next connection.'),
        S('Connection', 'How to connect · Wired alternative', 'Wireless & USB|USB only|Save changes', 1, 'For separate audio channels, choose USB only and Save changes. Unpair the iPhone from the car’s Bluetooth and connect a data cable.'),
        S('Audio', 'CarPlay calls · Call handling', 'CarPlay|Car Bluetooth', 0, 'For unpaired USB calls, choose CarPlay under Call handling and complete Set up calls if prompted.'),
    )),
    'driver-display': ('Driver-display maps or native icons', (
        S('Secondary displays', 'Driver-display video', 'Driver-display video', 0, 'Off is the default. On GM, choose video or native icons and HUD guidance, not both.'),
        S('Secondary displays', 'Android Auto display mode', 'Cluster|Auxiliary', 0, 'Choose the display role. With video on, Android Auto video resolution defaults to 1080p · H.265 with 720p · H.264 fallback.'),
        S('Secondary displays', 'CarPlay display view', "Apple's cluster view|Map only|Turn card only", 0, 'Apple’s cluster view is the default. The turn card needs active guidance; Apple and the navigation app decide the layout.'),
        S('Secondary displays', 'Apply the draft', 'Save changes', 0, 'Save. On supported GM setups, restart the head unit after first enabling video. USB: unplug and reconnect to apply.'),
    )),
    'directions-area': ('Fit the driver-display turn card', (
        S('Secondary displays', 'Driver-display layout', 'Directions area', 0, 'Select the driver display, then open Directions area. This does not resize the full map or main screen.'),
        S('Secondary displays', 'Directions area', (), -1, 'Drag the green box to move it, or drag a corner to resize it. Tap Done to stage the change.', 'box'),
        S('Secondary displays', 'Apply the draft', 'Save changes', 0, 'Save and reconnect. Check the card with guidance active; for Apple Maps, open CarPlay Home on the main screen.'),
    )),
    'troubleshooting-settings': ('Find controls for troubleshooting', (
        S('Diagnostics', 'Diagnostics', 'Open Diagnostics Dashboard', 0, 'Find system, network and supported microphone diagnostics here. They are not routine setup steps.'),
        S('OAL controls', 'Projection controls', 'File Logging|Upload Logs', 0, 'Turn on File Logging before reproducing a problem. Find the floating controls button, not the fixed green logo.'),
        S('OAL controls', 'Projection controls', 'File Logging|Upload Logs', 1, 'After reproducing, use the configured private upload. An app uploads only its own logs.'),
        S('OAL controls', 'Driver display', 'Restore driver display video', 0, 'If driver-display maps are black, select the maps page and use Restore driver display video when offered.'),
    )),
    'ev-and-routing': ('EV data and Apple Maps', (
        S('EV & routing', 'Vehicle data', 'Battery|Range', 0, 'Review the vehicle readouts. Android Auto shares data automatically when available.', 'focus'),
        S('EV & routing', 'Apple Maps', 'CarPlay EV data', 0, 'CarPlay EV data is on by default for eligible vehicle data. Check against the vehicle’s gauge.', 'focus'),
        S('EV & routing', 'Apply the draft', 'Save changes', 0, 'Save and reconnect. USB: unplug and reconnect. A routing estimate is not a substitute for the vehicle’s charging guidance.'),
    )),
}

# Validate exact UI labels and relationship anchors, not prose titles written for the guide.
LABELS = {
    'settings/SettingsScreen.kt': ('System UI visible', 'Fullscreen', 'show the GM bar again', 'Edit control area', 'Keep controls visible', 'CarPlayDisplaySettingsSection(viewModel, onNavigateToCarPlaySafeAreaEditor)', 'Phones', 'How to connect', 'Wireless & USB', 'USB only', 'Ask which phone to use', 'Connect automatically', 'What you need', 'Wireless network', 'Network name (SSID)', 'Wi-Fi passphrase', 'Car Wi-Fi BSSID', 'Save changes', 'AA Display Density (DPI)', 'Layout Width Target', 'Auto DPI', 'Auto (Recommended)', 'H.265 / HEVC', 'AA Resolution', '1440p (2560×1440)', 'Open Diagnostics Dashboard'),
    'settings/CarPlaySettings.kt': ('Head unit Bluetooth MAC (required)', 'CarPlay safe area', 'Calibrate safe controls', 'CarPlay UI scale', 'Auto sizing', 'Manual UI size', 'Show exact calibration', 'CarPlay status bar', 'Resolution / detail', 'Fit to window (standard detail tiers)', 'Automatic (H.264 + qualified HEVC)'),
    'settings/CarPlaySafeEditor.kt': ('CarPlay control area · 100 units = 1%', 'updateCarPlayDraft'),
    'settings/SafeAreaEditorScreen.kt': ('Main control area', 'Drag the edges to keep controls visible', 'doneLabel: String = "Done"'),
    'settings/AudioMicrophoneSettings.kt': ('Assistant microphone', 'Calls and Siri', 'Car microphone'),
    'settings/CarPlayCallSettings.kt': ('Call handling', 'Extra car ringtone', 'Set up calls', 'Car Bluetooth', 'Phone calls on and Media audio off'),
    'settings/CarPlayHotspotAudioSettings.kt': ('Car hotspot audio', 'CarPlay audio', 'Bluetooth media fallback', 'Applies on the next connection'),
    'settings/SecondaryDisplaysSettings.kt': ('Driver-display video', 'Android Auto display mode', 'Android Auto video resolution', '1080p · H.265', '720p · H.264', 'CarPlay display view', "Apple's cluster view", 'Directions area'),
    'settings/DirectionsAreaEditor.kt': ('Restore default', 'Done'),
    'settings/EvEnergyModelScreen.kt': ('EV & routing', 'Vehicle data', 'CarPlay EV data'),
    'components/ProjectionOverlayControls.kt': ('File Logging', 'Upload Logs'),
    'components/DriverVideoRestoreControls.kt': ('Restore driver display video',),
}

W, H = 960, 520
BG, PANEL, SURFACE, INK, SOFT, ACCENT, GREEN = '#101722', '#162133', '#202e44', '#eef3fc', '#b6c4d9', '#b4d2ff', '#8debab'


def font(size):
    return ImageFont.load_default(size=size)


def label(d, xy, text, size, color=INK, **kwargs):
    d.text(xy, text, font=font(size), fill=color, **kwargs)


def wrap(d, text, size, maxwidth):
    lines = []
    for word in text.split():
        if lines and d.textlength(lines[-1] + ' ' + word, font=font(size)) <= maxwidth:
            lines[-1] += ' ' + word
        else:
            lines.append(word)
    return lines


def button(d, box, title):
    d.rounded_rectangle(box, radius=12, fill=SURFACE, outline=ACCENT, width=2)
    label(d, ((box[0] + box[2]) / 2, (box[1] + box[3]) / 2), title, 18, anchor='mm')


def ripple(d, x, y, t):
    r = round(8 + 14 * t)
    d.ellipse((x-r, y-r, x+r, y+r), outline=ACCENT, width=2)
    d.ellipse((x-3, y-3, x+3, y+3), fill=INK)


def render(title, step, index, length, t):
    im = Image.new('RGB', (W, H), BG)
    d = ImageDraw.Draw(im)
    label(d, (34, 24), title, 33)
    label(d, (925, 36), 'ILLUSTRATED GUIDE', 13, SOFT, anchor='ra')
    d.rounded_rectangle((34, 92, 925, 382), radius=18, fill=PANEL)
    if step.motion in ('edges', 'box'):
        label(d, (58, 110), step.group, 22)
        panel = (58, 145, 755, 360)
        d.rounded_rectangle(panel, radius=13, fill='#111925', outline='#435777', width=2)
        for x in range(77, 745, 38):
            d.line((x, 151, x, 354), fill='#26354c', width=1)
        for y in range(156, 354, 28):
            d.line((64, y, 749, y), fill='#26354c', width=1)
        if step.motion == 'edges':
            left = round(96 + 84*t)
            box = (left, 176, 708, 329)
            d.rounded_rectangle(box, radius=5, outline=GREEN, width=3)
            d.line((left, 230, left, 274), fill=GREEN, width=8)
            if t > 0:
                ripple(d, left, 252, 0.4)
        else:
            right = round(617 - 84*t)
            bottom = round(322 - 20*t)
            box = (160, 172, right, bottom)
            d.rounded_rectangle(box, radius=4, outline=GREEN, width=3)
            for x, y in ((160,172), (right,172), (160,bottom), (right,bottom)):
                d.rectangle((x-5,y-5,x+5,y+5), fill=GREEN)
            if t > 0:
                ripple(d, right, bottom, 0.4)
        if step.motion == 'edges':
            button(d, (778, 154, 898, 201), 'Cancel')
            button(d, (778, 220, 898, 267), 'Clear')
        else:
            button(d, (770, 154, 904, 201), 'Restore default')
        button(d, (778, 303, 898, 351), 'Done')
    elif step.motion == 'swipe':
        label(d, (58, 109), step.group, 22)
        d.rounded_rectangle((58, 146, 898, 359), radius=14, fill='#101927', outline='#435777', width=2)
        if t >= 0.75:
            d.rounded_rectangle((59, 147, 897, 188), radius=10, fill='#304360')
            label(d, (478, 168), 'GM bar', 17, anchor='mm')
        y = round(148 + 115*t)
        d.line((478, 147, 478, y), fill=ACCENT, width=3)
        ripple(d, 478, y, 0.4)
    else:
        d.rounded_rectangle((49, 108, 233, 366), radius=13, fill='#111925')
        vehicle = step.page.startswith('Vehicle ')
        label(d, (65, 122), 'VEHICLE' if vehicle else 'OPENAUTOLINK', 13, SOFT)
        rail_title = 'Car settings' if vehicle else ('OAL controls' if step.page == 'OAL controls' else 'Settings')
        label(d, (65, 159), rail_title, 23)
        d.rounded_rectangle((63, 209, 219, 248), radius=10, fill=SURFACE)
        label(d, (73, 229), step.page.removeprefix('Vehicle '), 19, ACCENT, anchor='lm')
        label(d, (253, 117), step.group, 22)
        for row, name in enumerate(step.rows):
            y = 158 + row * 64
            active = row == step.target
            d.rounded_rectangle((253, y, 900, y+52), radius=11, fill=SURFACE if active else '#192638',
                                outline=ACCENT if active else '#344963', width=round(2 + t * 2) if active and step.motion == 'focus' else (2 if active else 1))
            if step.motion == 'entry':
                label(d, (271, y+13), name, 14, SOFT, anchor='lm')
                value = step.example_values[row]
                shown = value if row < step.target else (value[:round(len(value)*t)] if active else '')
                label(d, (271, y+35), shown, 19, ACCENT if active else INK, anchor='lm')
                label(d, (878, y+34), 'EXAMPLE', 12, SOFT, anchor='rm')
                if active and t < 1:
                    caret = 275 + round(d.textlength(shown, font=font(19)))
                    d.line((caret, y+25, caret, y+44), fill=ACCENT, width=2)
            else:
                label(d, (273, y+26), name, 21, anchor='lm')
            if active and t > 0 and step.motion == 'tap':
                ripple(d, 868, y+26, t)
    lines = wrap(d, step.instruction, 20, 842)
    assert len(lines) <= 2, (title, step.instruction, lines)
    for line, text in enumerate(lines):
        label(d, (35, 405 + 27 * line), text, 20)
    for i in range(length):
        left = 35 + i * 36
        d.rounded_rectangle((left, 482, left+26, 488), radius=3, fill=ACCENT if index == i else '#425573')
    label(d, (925, 484), f'{index+1} / {length}', 15, SOFT, anchor='rm')
    return im


def verify_labels():
    for name, tokens in LABELS.items():
        source = (SOURCE / name).read_text()
        for token in tokens:
            if token not in source:
                raise SystemExit(f'{name}: walkthrough label or wiring has changed: {token!r}')


def main():
    verify_labels()
    for slug, (title, steps) in GUIDES.items():
        frames, delays = [], []
        for index, step in enumerate(steps):
            scene = [render(title, step, index, len(steps), progress) for progress in (0, .28, .52, .8, 1)]
            # Keep unchanged glyphs and labels stable during the gesture; reuse one palette for the scene.
            palette = scene[-1].quantize(colors=256)
            frames.extend(im.quantize(palette=palette, dither=Image.Dither.NONE) for im in scene)
            delays.extend((1350, 100, 100, 100, 1300))
        gif = HERE / f'{slug}.gif'
        frames[0].save(gif, save_all=True, append_images=frames[1:], duration=delays, loop=0, optimize=True, disposal=1)
        with Image.open(gif) as decoded:
            assert isinstance(decoded, GifImagePlugin.GifImageFile)
            assert decoded.size == (W, H) and decoded.n_frames <= len(frames), slug
            total = 0
            starts = []
            for i in range(decoded.n_frames):
                decoded.seek(i)
                starts.append(total)
                total += decoded.info['duration']
            for index in range(len(steps)):
                initial = sum(delays[:index * 5])
                decoded.seek(starts.index(initial))
                start = decoded.convert('RGB')
                decoded.seek(max(i for i, t in enumerate(starts) if t <= initial + sum(delays[:4])))
                assert ImageChops.difference(start, decoded.convert('RGB')).getbbox() is not None, (slug, index)
            assert total == sum(delays) and 20_000 <= gif.stat().st_size <= 650_000, slug
            print(f'{gif.name}: {decoded.n_frames} frames, {total / 1000:g}s, {gif.stat().st_size:,} bytes')


if __name__ == '__main__':
    main()
