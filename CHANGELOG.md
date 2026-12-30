# Changelog

## Unreleased

- **Settings → EV & routing → Charge prep button** (experimental, off by default) adds a button during Android Auto navigation that sends the destination to the car's own Google Maps, so cars that precondition from it can warm the battery for fast charging. **Send automatically when parked** does this without a tap when the next stop is a fast charger; **Also send while driving** extends it to when the car is moving and no turn is close. **Include other map apps** adds a charger search for apps that share no destination, such as Waze. **Find fast charger in CarPlay** adds the same search while CarPlay is navigating. **Manual fast charge prep button** reopens a GM car's Charging app where you left it, then returns to OAL. If that app has no last page to show, its main screen opens instead. Long-press and drag any of these buttons to move it; **Restore button positions** in the OAL menu puts them back.

## 0.1.638 — Portrait screens, wireless port profiles, Android Auto background return

- **Portrait-only head units:** OpenAutoLink no longer locks itself to landscape in its manifest, and landscape and portrait screens are both optional features. Head units that support landscape still start in landscape. Portrait-only units can install and launch the app (#285). Vehicle confirmation on a portrait-only unit is still pending.
- **Wireless port profiles:** Under **Settings → Connection → Advanced connection settings → Wireless port profile**, choose **GM EV AAOS** (the default, unchanged ports), **GM AAOS 3.7**, or **Custom**. Custom sets each wireless CarPlay and Android Auto (WPP) port separately: a fixed port, an ordered list or range, or `0` to let Android choose. This helps when TCP 7000 is already in use, for example by factory CarPlay or another projection app (#284, #288). Per-function ports and the GM AAOS 3.7 preset were contributed by Eric Yanush (#288). The preset is based on testing on a 2025 Silverado. See the README and `docs/gm-aaos-3.7-wireless-carplay.md`. USB and CarPlay shared Wi-Fi/LAN are unchanged.
- **Android Auto background return:** Returning to OpenAutoLink after using a native car app no longer tears down a live Android Auto session just because the screen sent no new video while in the background. A recent protocol reply now also counts as proof that the connection is alive. If neither video nor a reply arrives, OpenAutoLink reconnects as before (#272).

## 0.1.637 — Keep wireless CarPlay connected when guidance starts

- On car hotspots, real-time music and navigation guidance now share a control port, avoiding a port limit that could disconnect CarPlay when a voice prompt starts.
- Compatible music apps can use buffered playback by default on the car hotspot. Other apps continue using real-time audio. To turn buffering off before the next connection, use **Settings → Audio → Advanced CarPlay audio → Buffered music**.
- If no TCP port is available for buffered music, CarPlay stays connected and can still use real-time audio.
- USB, shared Wi-Fi, Bluetooth media fallback, and Android Auto behavior are unchanged.

## 0.1.635 — Settings credits and support, plus CarPlay track controls

- Credits & legal notices and Support OpenAutoLink are now available directly below the reconnect guidance on every Settings page. The two icon-led controls keep their existing dialogs and do not save or reconnect anything.
- Includes the 0.1.634 fix for CarPlay steering-wheel Next/Previous track controls; no remapping is needed. Android Auto is unchanged. The separately reported CarPlay disconnect after route planning is not addressed here.

## 0.1.634 — Restore CarPlay steering-wheel track controls

- Fixed Next and Previous on steering-wheel controls in CarPlay. The fix sends track commands directly through the authenticated CarPlay session without waiting for the accessory metadata tunnel. Existing input mappings are preserved; no remapping is needed.
- Applies to wired and wireless CarPlay. This does not change Android Auto or address the separately reported CarPlay disconnect after route planning.

## 0.1.633 — Correct Android Auto sizing after launch

- Fixed a startup race that could show black bars at the top and bottom of Android Auto after updating or relaunching, even when Fullscreen was already selected. The projection now waits for the saved display mode and uses matching geometry before connecting; reconnecting or editing the control area is no longer needed to recover from this startup condition.
- Preserves saved display and control-area settings. No settings reset or re-pairing is required.

## 0.1.632 — App icon and floating button options

- **Settings → Display → App icon** switches between the standard icon and the same logo drawn as a white outline with no background, matching GM’s taskbar icons. It applies right away; if OpenAutoLink is pinned to the taskbar, pin it again after switching. Because the app’s launcher entry moved, a home-screen or taskbar pin from an earlier version may need re-adding once after updating.
- **Settings → Display → Floating OAL button** now uses the full-color OpenAutoLink logo and lets you choose a Round Android Auto style or Rounded square CarPlay style. It applies immediately without reconnecting.

## 0.1.630 — Complete navigation prompts, steady cluster reroutes, Always in Park controls

- Fixed Android Auto navigation voice prompts getting cut off early by giving prompt audio startup headroom and letting the active prompt finish playing before stopping its audio track.
- Kept instrument-cluster turn icon and text visible while Android Auto is rerouting, instead of briefly clearing and restarting the cluster card.
- Applied **Always in Park** to **Switch phone**, **Android Bluetooth settings**, and wireless phone/protocol switching. Real Park is still required for microphone diagnostics and EV telemetry uploads.

## 0.1.629 — Keep wireless CarPlay connected

- Fixed a startup timeout that could end wireless CarPlay after two minutes while projection was already active and playing audio.

## 0.1.628 — Restore normal CarPlay media status

- Removed **Hide CarPlay playing status** and its saved override. CarPlay reports Playing normally again; audio routing, Bluetooth fallback, and media commands are unchanged. This does not resolve intermittent playback pauses.

## 0.1.626 — Easier switching between CarPlay and Android Auto

- Pair iPhones in the car’s Bluetooth settings once. OpenAutoLink no longer asks you to pick an iPhone in its own settings. **Switch phone** still opens the vehicle’s phone list while parked.
- After switching from CarPlay, Android Auto has time to connect before CarPlay tries again. If needed, use **Connect Android Auto** on the parked recovery screen. Switching still depends on the phone and vehicle.
- Fixed a crash when using **Reconnect** during CarPlay. Automatic CarPlay recovery after ignition keeps trying within its startup window if Bluetooth preparation doesn’t start a session. Hotspot auto-join can still be intermittent.
- Audio has the shared **Save changes** button again; audio controls still autosave. **Hide CarPlay playing status** defaults on with CarPlay audio and applies on the next connection. It changes what the vehicle sees, not audio routing or media commands, and does not reliably prevent playback pauses.
- Replace the separate CarPlay UI-restriction enable switch with one shared **Always in Park** choice under **Settings → Input → Driving restrictions**. Off uses real vehicle state and keeps restrictions when Park is not qualified; on deliberately overrides Android Auto and CarPlay.

## 0.1.620 — Wireless CarPlay, direct Android Auto, sharper driver displays

- Connect a paired iPhone wirelessly on compatible car hotspots. Public GitHub builds still require your own compatible, authorized CarPlay authentication pair.
- Android Auto connects directly on compatible wireless setups. After updating the car app, **uninstall OpenAutoLink Companion from your Android phone**; keep Android Auto installed and Bluetooth paired. USB remains available.
- Android Auto driver-display video defaults to **1080p** when the hardware supports it and **720p** otherwise. Choose a resolution per display; existing explicit choices are preserved. Driver-display video stays off by default.
- Use one Connection screen to choose which phones and transports can connect. **Switch phone** ends wireless projection and opens the car’s phone picker while parked. Audio settings separate Android Auto, CarPlay, and shared controls, with Bluetooth calls distinct from projected sound.
- Existing screen-mode choices take priority when upgrading. Fresh installations start with the system UI visible.

Thanks to **@TristonFelix** for the Blazer hotspot findings and wireless CarPlay work ([#245](https://github.com/mossyhub/openautolink/pull/245)), and **@kh-badep** for selectable Android Auto driver-display resolution and testing it on a Cadillac Vistiq ([#247](https://github.com/mossyhub/openautolink/pull/247)).

## 0.1.604 — CarPlay EV diagnostics

- With file logging on, manual log uploads include the prepared CarPlay EV connector offer and values from completed local status writes, without GPS or destination details in the new EV records. Routing behavior is unchanged.

## 0.1.603 — Apple Maps EV range

- Share an estimated full-charge range when valid battery and range readings are available.

## 0.1.602 — Automatic Apple Maps charging estimate

- Provide a default average DC charging estimate without a vehicle allowlist. A saved **Advanced** value overrides the estimate; **Use automatic** restores it. OAL still requires valid battery and range readings from the vehicle.

## 0.1.601 — Car information permission

- OpenAutoLink requests **Car information** on Android Automotive when access is missing. While parked, tap **Allow** to enable live EV data. If no prompt appears, use **car Settings → Apps → OpenAutoLink → Permissions → Car information → Allow**.
- Includes the [0.1.600 updates](https://github.com/mossyhub/openautolink/releases/tag/v0.1.600): Apple Maps EV routing on compatible vehicles, higher-resolution CarPlay driver-display video, the optional EV Drive Card, and Android Auto reconnection improvements.

## 0.1.584 — USB-only connections and CarPlay driver-display views

- Add **Wired-only projection (USB)** in Connection settings for Android Auto and CarPlay. Keep separate normal connection modes, credentials and paired phones; turning the override off restores those choices. CarPlay must still be enabled separately.
- Block OAL automatic wireless discovery, pairing/bootstrap, queued wireless transport starts and recovery while wired-only is active. Retire OAL wireless helpers without turning off the car's Wi-Fi, internet, updates, uploads or Bluetooth phone calls. Preserve active USB projection and defer wireless session retirement during an admitted call. Explicit diagnostic network experiments remain separate; this does not promise to remove vehicle/OnStar or GM USB access prompts.
- Add per-display **CarPlay display view** choices: **Map with turn card** (default), **Map only**, and **Turn card only**. Save changes and reconnect to apply; unplug/reconnect for USB. iOS and the navigation app determine the supplied content. Thanks to **Mark Samberg (@mjsamberg)** for #234 and his Equinox EV testing report.
- Add saved-menu disk-restoration and migration regression coverage. The #229 reporter confirms the latest update retained placement; the earlier reset remains unreproduced, so no new position-reset repair is claimed.
- Software regression coverage is separate from physical vehicle acceptance. No re-pairing, clearing data, or display-settings reset is required.

## 0.1.583 — Wireless Android Auto startup recovery

- Retire a closed Android Auto prewarm waiter before it can consume a newly arrived car connection. Preserve live silent waiters and already received protocol bytes, with bounded read-ahead and exact socket/ticket ownership.
- Reinvite Android Auto when the exact waiter that suppressed its launch closes before bridging, without letting stale cleanup relaunch or interfere with a successor connection.
- Send WPP Wi-Fi credentials without first waiting for phone discovery. Start the bounded discovery opportunity after the credential exchange, keep it attached to that exact Bluetooth/session/interface/phone claim, and allow a later identity-matched Companion to activate the original bootstrap connection.
- Keep subnet and identity validation, explicit-stop/owner-change/streaming fences, existing legacy compatibility, and the calibrated secondary-display defaults. This is not a CarPlay or Wi-Fi association-policy change.
- Update the car and the matching **Companion APK** separately. No clearing data, re-pairing, or display-settings reset is required. The initial cause of the reported Wi-Fi loss remains unproven; software tests do not establish vehicle handoff acceptance. See [wireless startup recovery](docs/wireless-startup-recovery.md).

## 0.1.582 — Calibrated Android Auto driver-display defaults

- Start Android Auto secondary displays at **149 DPI**, independently of the main infotainment display and physical display metadata. The density control now explicitly explains that it does **not** affect CarPlay.
- Use the calibrated important-content rectangle **(192, 71)–(1788, 660)** on the supported **2000×810** direct driver-display drawable, while video still fills the whole drawable. Retain the existing safe fallback for other drawable sizes and routes.
- Move existing Android Auto density and supported directions-area settings to these defaults **once**. Later custom edits and Automatic choices persist; display enablement, Cluster/Auxiliary selection, unrelated preferences and CarPlay geometry are preserved.
- Include the wireless settings-reconnect, Companion socket ownership/watchdog and explicit diagnostic-server setup changes from the preceding updates. Install the matching **Companion APK** on the phone as well as updating the car; the car update alone cannot deliver the phone-side fixes. No re-pairing or clearing app data is required.
- Save changes and reconnect to apply driver-display changes. USB sessions require unplug/reconnect; active-call and protocol-switch protections remain in place. Vehicle connection recovery and navigation-app appearance still require physical confirmation.

## 0.1.581 — Driver-display density and final wireless recovery

- Add **Custom Android Auto density** under Secondary Displays, with an optional **80–320 DPI** slider for the selected driver display. Lower DPI makes phone-rendered text and cards smaller. **Automatic** preserves the previous behavior; turning the control off removes the override.
- Keep this independent of the main AA feed, CarPlay, Cluster/Auxiliary selection, Directions area and full video window. Preserve physical-density metadata and the existing video resolution; this is UI density, not map-camera zoom.
- Apply density changes through the existing **Save changes** transaction. Wireless reconnects when safe; USB keeps its admitted session until unplug/reconnect. Preserve saved display roles, safe areas and unrelated settings.
- Keep an active wireless Android Auto session available for its clean settings reconnect instead of stopping it through the USB handoff path first. Preserve actual protocol-switch retirement and USB/active-call deferrals.
- Fence Companion bridge cleanup to the exact failed socket so it cannot overwrite or close a replacement connection. Do not reuse a failed constructor socket on a later Android Auto attach; retain useful prewarm and never-pumped socket recovery.
- Leave the live-diagnostics server blank on a clean install and require explicit server setup before pairing or network delivery. Preserve explicitly configured endpoints and remembered pairings.
- Fence Companion connection-status publication and watchdog retries to the current proxy/socket generation, so an old callback cannot overwrite its successor and an obsolete timer cannot relaunch AA or replace the successor's watchdog.
- Install the matching Companion update for the phone-side socket fixes. No re-pairing or settings reset is required.

## 0.1.580 — Wireless reconnect recovery and explicit diagnostics

- Preserve an active wireless AA session for its clean settings reconnect, with USB/call deferrals retained.
- Fence failed Companion socket cleanup and retain useful prewarm recovery.
- Leave the diagnostic server blank on clean installs; preserve saved endpoints and pairings.

## 0.1.579 — One shared Always in Park override

- Make Always in Park a single saved choice shared by Android Auto and CarPlay, with one control at the top of Input settings instead of a duplicate CarPlay-only switch.
- While enabled, consistently present Park, zero vehicle speed, an engaged parking brake and unrestricted driving status to Android Auto, including startup, reconnect and later vehicle updates.
- Turning the override off immediately restores available real Android Auto sensor values; when no real samples exist, restore restrictions rather than leave a synthetic parked state active.
- Apply the same saved choice to CarPlay main-screen UI restrictions on the next connection, independently of its saved vehicle-based restriction control. Reconnect CarPlay after changing the setting.
- Preserve an enabled legacy CarPlay choice when no shared choice has been saved. An explicit shared Off always wins, and stale CarPlay drafts cannot change the shared switch.
- Keep the override off by default. Raw vehicle data, navigation, energy learning, secondary-display restrictions and video permissions are unchanged. Use only while safely parked.

## 0.1.578 — Correct Android Auto parked-only app access

- Fix GameSnacks and the Android Auto Customize launcher action being blocked as “Not available while driving” when the vehicle is in Park.
- Translate vehicle gear values into Android Auto’s separate gear codes instead of sending the raw vehicle value. Park, Drive, Reverse, Neutral and numbered forward gears are mapped explicitly; unknown or invalid values are not invented as Park.
- Preserve driving restrictions and the independent Always in Park preference. This correction does not change CarPlay behavior or bypass parked-only checks while in Drive.
- Verify parked access and Drive revocation against Android Auto, with regression coverage for valid and invalid gear values.
- No re-pairing, settings reset or companion setup change is required.

## 0.1.577 — Android Auto wake and connection recovery

- Remove a shutdown lock-order defect that can freeze the car app when a media Pause command overlaps Android Auto disconnect cleanup, preventing later automatic connections.
- Retire a failed startup transport immediately when it closes before Android Auto negotiation, rather than retaining it until the startup watchdog expires.
- Preserve current-session command delivery, stale-session rejection, intentional disconnect behavior, and CarPlay media ownership.
- Both repairs have regression coverage. Confirmation of the reported freeze and reconnect behavior in a vehicle remains pending.
- Companion application behavior and connection setup are unchanged; no re-pairing or settings reset is required.

## 0.1.575 — Maps on your driver display

Includes the accumulated driver-display and Settings changes since public GitHub release 0.1.555.

### Driver-display maps

- Show Android Auto or Apple CarPlay maps on the driver display alongside projection on the main infotainment screen. **Driver-display video is off by default.**
- On GM, choose maps OR native navigation icons/HUD guidance—not both. GM's privileged navigation/display restrictions prevent simultaneous use; this trade-off is why video ships disabled.
- Enable **Settings → Secondary Displays → Driver-display video**, then **Save changes**. After first enabling it, manually restart the GM head unit: while parked, hold steering-wheel **End Call** for about **30 seconds**, then wait for the head unit to restart itself.
- **Your phone controls what appears on the driver display.** OAL displays the video supplied by Android Auto or CarPlay and your navigation app, with some layout customization options. Layout and information can change with Android Auto, iOS/CarPlay and navigation-app updates.
- Android Auto offers **Cluster** and **Auxiliary** roles; Google Maps' Auxiliary view adds destination and speed information. CarPlay has no equivalent selector in OAL.
- Keep the full video window automatic. The optional **Directions area** editor adjusts only the inner safe area when directions or other non-map content are hidden or cut off, with a bounded **30-second preview**. **Done** returns a draft; **Save changes** applies it. Preserve existing custom areas and provide **Restore default** for the inner area.

### Display return and lifecycle

- Preserve the negotiated Android Auto and CarPlay secondary streams while their video window is hidden, and safely reattach video when the current window returns.
- Improve GM page-return handling and provide **Restore driver display video** as a video-only fallback in the floating menu. It does not reconnect the phone; when no secondary stream is negotiated, the menu directs the user to Reconnect instead.
- Fence stale display callbacks, queued frames and replaced output owners; retain cleanup obligations rather than treating an incomplete close as success.
- Preserve native navigation guidance when driver-display video is off, without a separate coexistence toggle.

### Clearer Settings and diagnostics

- Group explanations beside their controls throughout Connection, Display, Secondary Displays, Video, Audio, Input, EV configuration and Diagnostics, with clearer section boundaries and readable content widths.
- Preserve saved preferences and existing save behavior. Audio/call choices save automatically; connection, video and display changes use **Save changes**. Wireless reconnects automatically when safe. For USB, unplug and reconnect after saving to apply the next-session settings.
- Expand opt-in read-only live diagnostics, endpoint-specific consent and pairing, and bounded secondary-display/page-return diagnostics. Diagnostic observations do not control the vehicle or replace normal setup.

### Companion

- Keep Wi-Fi scan permission denial from starting a scan-dependent service, while retaining the normal positive scan path.
- Treat unavailable Bluetooth-name access as optional rather than failing the connection setup.

See [Driver-display settings](docs/secondary-presentation.md) for the walkthrough and [README photos](README.md#driver-display-maps--oal-01575) for Android Auto and CarPlay examples.

## 0.1.555 — Restore CarPlay audio when phone playback resumes

- Restore music and navigation audio when phone playback resumes after switching away from OpenAutoLink, without a separate Resume button.
- Keep calls and Siri in control until they finish, and prevent stopped playback or an old connection from restoring audio unexpectedly.
- Each fresh phone playback transition gets one recovery attempt. Phone autoplay can also bring OpenAutoLink audio back while another car input is selected.
- Same-session audible recovery still needs confirmation in the vehicle. This does not change call routing, microphone pickup, echo, outgoing-call presentation or artwork compatibility.

## Unreleased — CarPlay calibration and status-bar setup

- Explain when Auto sizing uses a hardware estimate or fallback calibration. Show Last frozen offer separately from the next-session draft; Offered locally and Ended describe the receiver, not confirmed phone rendering.
- Add initially collapsed exact manual calibration entry using the existing 100–400 mm range and saved valid choices.
- Add next-connection Automatic, Bottom and Driver side CarPlay status-bar placement, independent of UI density.
- Keep physical-size experiments separate from normal builds; retain the compatibility policy and existing baseline.

## Unreleased — CarPlay video hotfix

- Restore the previous CarPlay scaling policy after black-screen reports with the extended calibration range in 0.1.551.
- Return saved out-of-range calibrations to the 200 mm baseline without clearing app data; preserve valid 100–400 mm choices.
- Preserve the call, audio recovery, Bluetooth warning and USB Save improvements from 0.1.551.

## Unreleased — CarPlay calls, native Audio and easier display setup

Includes the 549 and 550 updates and subsequent changes since public release 0.1.548.

### Calls and microphones
- Use the owner-tested CarPlay car-microphone capture package for normal calls and button-initiated Siri, without diagnostic arming. Improve foreground protection and cleanup when projection ends or reconnects.
- Add autosaved, protocol-specific Audio settings and persistent CarPlay call setup. Keep existing Android account approval, explain the remaining permission/account steps, and recover safely from interrupted permission prompts.
- Support native incoming-call presentation and steering-wheel Answer/Reject/End on compatible vehicles. Keep Extra car ringtone Off by default to avoid requesting an additional vehicle ring. CarPlay's main UI can show the contact while the cluster still shows Unknown; caller identity is not fixed.
- Recommend CarPlay calls with the iPhone unpaired from vehicle Bluetooth. Add a red warning that Bluetooth can cause repeated media pauses, including with Media audio off. Car Bluetooth remains an explicit alternative, not a pause-loop repair. Android Auto still requires Bluetooth Phone calls for cellular audio.

### Native Audio and background operation
- Add OpenAutoLink discovery in vehicle Audio, a Connected phone playback entry, shared native-Audio launcher and clearer disconnected/connecting states. Browse/start the current phone and use available Play/Pause/track controls; choose apps and tracks in projection.
- Add guarded recovery through ordinary native Play when returning from another source, without a separate Resume audio button. Keep phone playback metadata separate from local output state so a compatible host can request playback again. Automatic music-and-navigation recovery still needs vehicle confirmation; phone-only Play is not a guaranteed substitute.
- Improve background media/connected-device foreground protection, microphone eligibility and service-loss cleanup. Keep call/Siri ownership separate and prevent replaced sessions from controlling the current connection.

### Saving and display setup
- Rename the settings action to Save changes. On actual USB connections, persist settings without restarting projection and show the physical unplug/reconnect instruction. Wireless reconnects automatically when safe; calls defer the reconnect.
- Expand CarPlay manual calibration to 100–2000 mm without changing saved values. Auto uses reliable display estimates or the saved calibration fallback when measurements are missing/unreliable. Left requests smaller UI/more content; right requests larger UI/less content. The iPhone chooses final layout and may apply steps or limits.
- Refresh the Audio/call walkthroughs and retain clearly labeled prior app illustrations. The new red Bluetooth warning is not shown in those retained renders.

### Diagnostics and limits
- Add bounded media/readiness comparisons and background numeric capture/playback history to authorized manual diagnostic ZIPs, including retained media evidence with File Logging Off. No raw microphone/call audio recordings or automatic uploads.
- Add an explicit local media-host APK ZIP save, separate from log upload. It saves public APK files only, not private app data; vendor rights and document-provider availability still apply.
- Call setup and native controls depend on the vehicle. Microphone pickup, echo/double-talk, Siri recognition, source return, reconnect and ignition behavior still need testing on each affected setup. Bluetooth pause loops, cluster Unknown callers and broad vehicle compatibility are not claimed fixed.

Thanks to Adam Harlow for native GM Audio discovery/browsing and background-media work that informed this integration.

## 0.1.545 — Android Auto touch alignment, CarPlay setup and experimental diagnostics

Includes all changes since public GitHub release 0.1.541, including the earlier Play-only 542–544 updates.

### Current CarPlay guidance
- Document two normal USB setups consistently: leave vehicle Bluetooth unpaired for CarPlay music/navigation, or retain pairing with Phone ON / Media OFF, disconnect/reconnect using the Android Bluetooth settings button, and return to OAL with OAL selected for separate music/navigation volume and native HFP calls.
- Preserve the owner's successful paired-call interval and exact native Phone settings: Active Call OFF (“Show active call view when answering call”), Privacy ON (“Only show call alerts in cluster”). GM may restore Media after leaving/waking the car; repeat the manual Media-OFF/disconnect/reconnect procedure when needed. No automatic persistence is promised.
- Retire Bluetooth-selected/Media-ON playback as a primary recommendation: it shares guidance/media volume and later owner testing still reproduced pauses. Car microphone input for calls/Siri works for some users, fails for others and can work in one session but not the next on the same car, including the maintainer's. We are investigating; do not rely on it yet. Calls may instead use the iPhone. Experimental diagnostics are not required for native HFP calls.

### Included local 0.1.542 — Bluetooth reconnect observations
- Add optional local Bluetooth reconnect timing and user bookmarks, with bounded manual-log-upload evidence. Distinguish observed profile transitions from user-reported Media/source state; no private policy readback, automatic profile enforcement or durable pause fix.
- Make the existing manual CarPlay receiver Bluetooth address setting shared by USB and wireless, retaining the saved wireless value and blank-value compatibility. Validate the car address; do not change Android Auto's independent override or networking identity. This does not pair the phone or register native projection ownership.

### Included local 0.1.543 — Native media-session experiment
- Add default-OFF INACTIVE testing alongside Playing-status suppression. Apply on reconnect/future exact owners; active owners retain their original mode. INACTIVE withholds native session activation/title/art while preserving independent projection audio and Bluetooth behavior; native source controls/targeting may change.
- Owner testing did not stop pauses with INACTIVE; lost title/art is not a successful workaround. Neither media-session experiment is required by the current setup guidance.

### Included local 0.1.544 — Microphone and native-call experiments
- Add sequential Java AudioRecord/native AAudio local comparisons at recognition/48 kHz/two channels, with numeric signal and close/join results rather than recordings. Keep projection/capture exclusion until exact receiver and native recorder retirement is acknowledged; failed cleanup blocks unsafe reuse.
- Provide direct local capture choices and simple process-lifetime live-microphone/media toggles until Off or app restart. Changes affect new recorders/sessions, not an active owner's frozen profile. Neither AAudio opening nor nonzero sample counts establish usable speech; the owner comparison still returned zero-valued input, not a cabin-microphone repair.
- Add experimental incoming CarPlay call observation and managed Android Telecom integration with separate default-OFF Native call integration and Native Answer/End controls. Android owns account enablement; supported single-incoming-call commands are separately fenced. Reject, outgoing, hold and conference controls are unsupported; native GM/cluster and physical call acceptance remain unverified.

### Local 0.1.545 — Account permission and diagnostic placement
- Request READ_PHONE_NUMBERS through Android only on explicit experimental account enablement, for OAL's own-account readback on Android 12/API32 and Android 14/API34. Keep denial/revocation UNKNOWN, fence stale permission results and separate registration from readback/user enablement. This permission is not a regular Bluetooth Phone calls/HFP requirement.
- Move the experiment to Diagnostics → Native CarPlay calls, with Android call-account settings, refresh/removal and bounded stage/result receipts in manual logs. A successful settings launch is not proof that the OEM exposes a usable OAL account page.
- Map Android Auto touch to the phone-selected logical video geometry, preserving the decoder's visible crop rather than requested frame headers. Bind queued input to its exact session/selection and reject stale work across reselection/reconnect. Host regression checks and fresh ARM64/x86_64 JNI compile/link passed; physical USB/WPP touch retesting remains open. These software checks are not a vehicle-success claim.

### Limits and release status
- Microphone/native-call work is experimental, attempting a better and more native CarPlay experience, and is not ready. Car-microphone success varies across users and sessions, including the maintainer's car; suspected GM AAOS-specific microphone/routing behavior is still being investigated, not a confirmed HAL cause or an all-GM/other-OEM conclusion. No universal Siri, cabin-microphone, cluster, hardware or automatic-reconnect repair is claimed.
- No companion runtime changes in the inspected 0.1.541-to-base range; public artifacts must remain credential-free. No GitHub release, tag, Play/store upload or device action is performed by this documentation preparation. Final combined-source gates, artifact checks and publication remain with the release controller.

## 0.1.541 — Correct Android Auto charging connectors

- Translate raw AAOS vehicle charging-connector values into Android Auto's connector definitions before advertising them. CCS1 is no longer mislabeled as CCS2 when the vehicle reports raw connector value 5; CCS2, CHAdeMO and legacy Tesla/GBT values use explicit mappings rather than unchecked casts.
- Apply the same conversion to the direct car receiver and headless bridge. Preserve the existing J1772/CCS1 fallback for missing vehicle data; unsupported values remain unknown rather than becoming a different plug or an assumed US connector.
- Verification is based on Android Auto, phone Maps and native AAOS Maps/framework decompiles plus software regression tests. The additional Type 2 entry in the reported Equinox session and the vehicle retest remain unverified; this does not claim to change physical charging, location settings or adapter compatibility.
- No companion runtime changes. Matching public artifacts remain credential-free. Distribution stays on the original and Groups 2–5 Automotive Internal listings; Community and tester memberships are unchanged.

## 0.1.540 — CarPlay cluster units and Bluetooth controls

- Carry sourced CarPlay step/destination display distance units through cluster publication (issue #200), preserving independent estimate expiry and unavailable-value safety.
- Expose the alternate parked Android Bluetooth settings screen on supported vehicles. OAL opens an eligible system screen without changing profiles; this is a launcher feature, not a new paired USB CarPlay setup recommendation or a persistent GM-profile workaround.
- Include prior local 538/539: fuller input census, numeric normal-projection capture/decoded/output signal observations, exact recorder acquisition/release accounting and receiver-close retry protection.
- Retain bounded terminal numeric capture summaries and own-route/policy observations for manual log upload. Add separate opt-in parked qualification-history/live-capture experiments; no forced unsupported wire offers or silent fallback.
- Add default-OFF native Playing-status announcement suppression testing, not playback-command suppression; native progress/indication/controls/targeting may change. Memory-only 15-minute arms affect future exact owners; active owners keep frozen choices until retirement and reconnect. Media audio ON behavior remains pending parked testing and owner acceptance.
- No audio recordings or automatic uploads. Reliable two-way CarPlay microphone audio remains unverified; Siri is not fixed. No companion runtime changes; matching public APKs are version-aligned and omit private CarPlay authentication assets.

## 0.1.537 — CarPlay call microphone audio

- Restore normal CarPlay call capture using Voice Recognition at 48 kHz, two channels averaged to the negotiated mono uplink. No experiment arming is required. Explicit manual experiment overrides remain available; Siri/default capture and Android Auto routing are unchanged. Advertise call input only when the exact capture shape and encoder qualify; no speculative fallback or mid-call source switching.
- Owner testing of the selected configuration produced usable call audio. Software verification covers authenticated transport, conversion, sample-clock progression, permissions and exact-owner retirement; echo, double-talk, other vehicles and the installed production default still require validation.
- Preserve the bounded maneuver-definition window across local route expiry without preserving displayed guidance, ownership or stale estimates. Reacquisition requires explicit active state and a nonempty current selection; stop, arrival and session retirement still purge definitions.
- Keep destination guidance until source arrival/stop/clear instead of ending it on a guessed ten-second arrival timer. Preserve deliberate host-stop suppression and unavailable-distance safety.
- Avoid redundant unchanged-volume platform calls during audio write retries, preserving gain changes, mute restoration, track replacement and failed-call retry behavior.
- Combined app, receiver and companion debug/release gates: 4,922 test cases, zero failures/errors, two existing optional skips. Release lint and native debug/release gates passed with stable inputs; each production delta independently reviewed.
- Remaining limits: the brief stoplight distance-expiry dropout, missing AA music metadata and the initiating cause of the earlier whole-head-unit freeze are not claimed fixed. No companion runtime changes. Original and Groups 2–5 Automotive Internal only; Community and tester lists unchanged.

## 0.1.535 — cluster guidance recovery and microphone comparisons

- Keep CarPlay's advancing maneuver-definition window from evicting the upcoming turn while protecting the previous selection. Retain a bounded current-display snapshot separately; preserve explicit clear, stop, arrival and ownership expiry.
- Preserve valid formatted-only navigation distances, including sourced zero feet. On the AAOS publication path, withdraw guidance when step distance is missing and resume when it returns; omit destinations without their own distance rather than inventing zero or borrowing step distance.
- Keep destination ETA independent of the next turn's ETA. Unknown destination times stay unknown; sourced zero and positive times remain valid. These changes avoid a null-distance failure found in an archived host serializer; installed-host crash causality and physical cluster recovery remain unverified.
- Add an optional parked microphone-source comparison at fixed 24 kHz mono: recognition → communication → recognition. Retain up to twelve immutable numeric diagnostic summaries for manual upload, including completion delivered after another run begins. No audio recordings are stored or uploaded.
- Preserve permission, Park, foreground, projection and capture-exclusion gates. Normal CarPlay/Android Auto microphone routing and automatic projection handoff are unchanged. This is diagnostic support, not a claimed call-microphone repair.
- Verification: full app, receiver and companion debug/release suites completed 4,804 test cases with zero failures/errors and two existing optional skips. Both native build variants, app release lint, corrected receiver release lint and independent combined-source review passed. Final permission-boundary change additionally passed fifteen focused tests per variant.
- Missing Android Auto music metadata remains unresolved. Vehicle cluster rendering, installed-host compatibility and physical microphone/call outcomes require owner testing. Distribution remains the original and Groups 2–5 Automotive Internal listings; Community and tester lists are unchanged.

## 0.1.534 — microphone diagnostics and connection recovery

- Add an explicit, foreground-only parked microphone diagnostic with passive input inspection and separate channel, sample-rate and preferred-input comparisons. Report requested/recorder/client/device formats, route stability and numeric signal aggregates without recording or uploading audio.
- Require fresh actual Park on automotive devices, explicit consent, no active/connecting projection and safe recording policy. Cancel on background/tab exit, policy loss or deadlines; retain capture exclusion until the recorder actually releases. Normal CarPlay and Android Auto capture settings are unchanged when the tool is idle.
- Save only the latest completed numeric result for the existing manual log uploader. A completed procedure or nonzero samples do not establish speech recognition or caller audibility.
- Preserve useful wired CarPlay failure guidance when Android Auto resumes. Reject a fenced USB attachment before another destructive handoff and avoid the repeated picker loop; retain the separate explicit permission-denial retry path. The initial network-control timeout remains unresolved.
- Restore persistent amber/green/red upload status, clear success wording and safe failure codes in the single OAL menu. Keep the upload action visible and prevent duplicate uploads.
- Physical tablet testing confirmed channel/rate comparisons, stable route reporting, absent preferred-input rejection, Home cancellation, consent reset and subsequent capture reservation availability. GM input mapping, car microphone recovery and two-way CarPlay call audio remain unverified.
- No companion runtime changes. Distribution remains the original and Groups 2–5 internal listings; Community and tester lists are unchanged.

## 0.1.532 — cluster guidance and vehicle data

### Cluster guidance and maneuver coverage
- Withdraw unavailable guidance instead of sending a loading Trip that GM labels “Rerouting”; retain source-route identity so a later usable instruction can restart guidance. Preserve deliberate host stop, arrival and generation ownership boundaries.
- Retain CarPlay's selected maneuver across omitted-current route deltas and quiet intervals within the finite route lifetime. Explicit empty selection, route replacement, stop and arrival still invalidate guidance. Expire dynamic estimates independently rather than letting unrelated fields renew them.
- Apply AndroidX roundabout constraints by maneuver family: generic entry/exit cannot carry an exit ordinal; combined types require a sourced positive ordinal. Unsupported direction or geometry does not become an invented left turn, straight arrow or exit 1.
- Expand original directional vector coverage and legacy Android Auto ferry/roundabout mapping; clear old turn artwork and maneuver-only fields when a new turn arrives while preserving distance-only delta behavior.

### Vehicle metadata, GPS and optional CarPlay restrictions
- Supply source-qualified vehicle identity, connector metadata and outside temperature through the existing production adapters. Retain missing/unsupported outcomes; do not invent EV profiles, capacities or charging powers.
- Keep GPS provider/source timestamps and freshness distinct from forwarding time. Physical phone GPS-source selection remains unverified.
- Add independently saved, default-OFF vehicle-based CarPlay UI restrictions and a separate default-OFF Always in Park override. Missing/stale gear stays restricted unless the explicit override is enabled. Neither option changes actual gear, Android Auto policy or video permission.
- Use the same observation receipt sample for gear status authority, avoiding a second clock sample invalidating an otherwise valid observation.

### Verification and limitations
- Full app, receiver and companion debug/release suites: 4,576 test executions, zero failures/errors, two existing optional private-archive replay skips. Independent source review, real Android vector rendering, both native ABI builds, and app/receiver release lint passed.
- Physical cluster recovery/glyph rendering, vehicle-data/phone GPS-source consumption and restrictions remain vehicle-specific acceptance gates; software verification does not claim these reported failures are resolved on every vehicle. Direct-AA numeric roundabout angle rendering remains deferred until its source convention is proved; current phone artwork and neutral fallbacks remain available.
- No companion behavior changes. Internal Play distribution covers the original and four existing capacity-group listings only; the paused Community track and tester lists are unchanged.

## 0.1.530

### Multiple iPhones with CarPlay
- Remove the persistent first-iPhone-only pairing restriction. Preserve the existing receiver identity and remembered phone keys when another iPhone connects; no app-data reset is required.
- Allow one additional cryptographically verified phone within each bounded, authorized USB or wireless bootstrap. Keep existing-key replacement forbidden, trusted reconnects available, exact transport/owner checks and one active projection session.
- USB continues to use the attached phone rather than a saved preferred-phone list. WPP continues to follow the incoming phone selected by the vehicle; its identity correlation and active-session protection are unchanged.
- Wireless CarPlay retains explicit bootstrap selection. This does not add automatic wireless-phone arbitration, resolve GM wireless ingress, change Bluetooth profiles, or fix the separate CarPlay audio issues.
- Add persistence/restart, A → B → A cryptographic verification, enrollment deadline/capacity and real receiver/socket pairing regressions. Physical two-iPhone vehicle acceptance remains pending.
- No companion behavior changes; the matching companion APK is version-aligned only.

## 0.1.528

### USB permission retry after explicit selection
- Allow a fresh explicit selection of the currently attached iPhone to request USB access again after a denied permission result. Keep automatic retries suppressed and retain real platform permission enforcement.
- Bind picker entries to manager-qualified attachment receipts so stale entries cannot authorize a replacement after detach, manager restart or same-address reattachment. Preserve one-shot owner, cancellation and replacement-consent fences.

### CarPlay return to the car
- Supply the OpenAutoLink logo and label for CarPlay's return-to-car tile.
- Route authenticated, current-session generic return requests to background OAL without stopping CarPlay transport or audio. Reopening OAL retains the existing presentation reattachment path rather than deliberately reconnecting.
- Reject stale-session and retired-Activity requests, coalesce repeated requests, and keep unsupported URL and video-player actions separate from generic return.
- Physical iPhone tile rendering, OEM landing behavior, retained audio and same-session return still require vehicle verification. This does not fix the separately investigated Bluetooth audio interruption or explain the original permission-denied callback.
- No companion behavior changes; matching GitHub companion APK is version-aligned only.

## 0.1.527

### CarPlay cluster guidance recovery
- Preserve the route's bounded maneuver-definition cache when a quiet interval makes the displayed instruction stale. A fresh explicit turn selection can restore cluster guidance without requiring the iPhone to resend the same maneuver details.
- Keep stale instructions hidden until that confirmation, expire old distance/time estimates, and retain existing route-expiry, stop, arrival, cancellation and host-stop behavior. Do not hold an obsolete turn on screen indefinitely.
- Add parser-to-host regression coverage for the captured quiet-interval failure and deadline, selection, cache-bound and route-replacement cases. Vehicle recovery still requires confirmation on this build.

### Uninterrupted launcher entry
- Remove the automatic Projection controls dialog when opening or returning to OAL from the launcher. Continue directly to the normal app screen.
- Keep Settings and Restore button positions available through the movable OAL-logo menu. Projection connections, saved transport choices and VPN/upload routing are unchanged.
- No companion behavior changes; the matching companion APK is version-aligned only and is not required for these car-side fixes.

## 0.1.526

### Wired CarPlay mode selection
- Distinguish confirmed CarPlay mode (USBMUX, NCM and Apple Ethernet) from a compatible USBMUX/NCM configuration that still needs the mode request. Reuse confirmed mode without requesting another switch.
- Attempt one bounded mode transition when needed. Preserve older-peer rejection fallback only for the unchanged attached, permitted device and current owner; retain replacement consent and detach/cancellation fences.
- Add finite mode-decision, transition-result and selected-descriptor receipts to uploaded logs. No raw device identifiers, packet replay, generic USB resets, audio or authentication changes.
- Correct the Release APK badge to show actual release-event runs instead of a historical cancelled manual build; failed release builds still show red.
- Full debug/release app, receiver and companion verification: 4,170 tests, zero failures/errors, two existing optional private replay skips. Independent exact-tree review passed. Physical first-connect/replug improvement and the cause of the prior vehicle failure remain unproven until vehicle testing.
- No companion behavior changes; matching GitHub companion APK is version-aligned only.

## 0.1.525

### One movable OAL controls menu
- Replace separate floating buttons with one OAL-logo button. Tap for supported actions; hold and drag to reposition it. Start centered, with a one-time drag hint.
- Reclaim the fixed recovery strip and hidden-system-bar space while respecting visible system controls and cutouts. Preserve preferred placement across temporary window, inset and UI-size changes; Restore button positions recenters the logo.
- Keep diagnostic/maintainer enable gates. Normal menu actions no longer depend on retired floating-button visibility settings, including previously hidden Phone Switcher buttons.
- Offer best-effort launcher re-entry recovery without interrupting fresh startup. Actual GM launcher delivery remains unverified.
- Default native OAL interface size to 125% without overriding saved choices. Display the build version in Settings with a small internet-enabled Wi-Fi update reminder.
- Leave Android Auto/CarPlay video geometry, projected touch mapping and stream scaling unchanged. Vehicle display-transition acceptance remains pending.

### Bounded CarPlay startup diagnostics
- Add sanitized startup packet classifications and native USB write timing to distinguish forwarding, write completion, and control-connection admission.
- Exclude diagnostic observer work from native write timing; stop new reservations at accepted-owner admission, before fallible session setup. Keep disabled/capped observations out of the diagnostic monitor.
- Preserve exact-owner retirement and bounded export in uploaded logs without raw network identities or payload bytes. No new retries, framing, timeout policy, authentication or audio changes; this does not claim faster startup or phone consumption.

### Test isolation and compatibility
- Keep JVM component fixtures from unintentionally starting process-wide Bluetooth services; add runtime application-identity regressions without weakening token-visibility assertions.
- No companion source or behavior changes. The matching public companion APK is version-aligned only; these car-side changes do not require a companion update.

## 0.1.524

### CarPlay startup diagnostics and bounded writes
- Bound USB NCM writes so a stalled endpoint cannot wait indefinitely. Report control-listener timing and endpoint-write receipts without claiming that receipt proves peer consumption or first video.
- Preserve USB authorization, session ownership, first-video recovery and admission checks. Startup timing and sustained projection still require vehicle verification.

### Log-upload token visibility
- Add an accessible Show/Hide upload token action. Tokens start masked; disclosure is local, resets when leaving/reopening the field, and does not persist or change the token.

### OAL interface size
- Add Normal, Large, and Extra Large sizes for OAL menus, text, and controls, independent of Android Auto/CarPlay stream settings. Apply immediately without reconnecting and preserve the system font-size preference.
- Keep settings navigation scrollable at larger sizes and use the available settings-pane width. Normal preserves the existing size; Large is the recommended option when the car UI is too small.

### Floating-control recovery
- Measure floating buttons independently so shrinking the display does not squeeze later buttons or their icons away. Default positions wrap into extra columns when needed.
- Keep a fixed OAL controls menu separate from draggable positions. It provides Settings and every enabled/supported action even when saved buttons overlap; Restore button positions resets only overlay placements, including disabled controls.
- Reproject saved positions from known layout geometry instead of inferring anchors from already-offset buttons. Cancel stale drags when the available area changes.
- On windows too small for the full set of buttons, use the fixed menu rather than shrinking or stacking inaccessible controls.
- Bound controls to the clipped, system-bar/cutout-safe window area without changing the video viewport. Keep them above the Stats panel and preserve physical placement in right-to-left layouts.
- Does not change Android Auto/CarPlay stream scaling, touch mapping, connection behavior, or other saved settings. Vehicle confirmation is still required.

## 0.1.523

### CarPlay first-video recovery
- Fix a configuration-publication race introduced with 0.1.521 background-video retention that could discard the first keyframe arriving while the decoder worker waited for input.
- Preserve the current decoder and queued frames for identical codec configuration notifications; genuinely changed configurations still create a new fenced decoder receipt.
- Add bounded configuration, decoder-reconfiguration and recovery-reason diagnostics without exporting raw codec data.
- Preserve surface/session ownership, stale callback rejection, background retention, audio and USB permission behavior.
- Debug/release suites passed per variant: app 1,344, receiver 478, companion 118; one optional private-archive app replay test skipped per variant. Independent scoped review passed.
- Vehicle first-video latency, sustained rendering and unplug/replug recovery still require verification. No guarantee of under-10-second startup or a single USB permission prompt.

## 0.1.522

### USB startup recovery
- Fix the 0.1.521 silent authorization wait after USB mode switching that could cancel startup and return to the phone picker.
- Request permission for the exact admitted initial/replacement device when Android has not granted access, preserving the same connection attempt and platform authorization checks.
- Two real permission approvals can still be necessary across USB re-enumeration; a single system prompt is not guaranteed. Vehicle verification remains pending.

### CarPlay startup feedback
- Show a compact Waiting for video indicator until the current presentation actually renders a frame.
- Fence queued USB/Wi-Fi presentation replacements against predecessor rendered telemetry, and hide the indicator on stop/failure and behind projection dialogs.
- Debug/release unit suites passed: app 1,344, receiver 467 and companion 118 tests per variant; one private-archive-dependent app test skipped per variant.
- No companion behavior changes or claim of faster final-approval-to-first-render timing.

## 0.1.520

### Android Auto USB
- Repair Android USB access-result delivery after the unified CarPlay USB integration; permission callbacks now match the registered receiver.
- Clear stale permission requests when a phone disconnects or an exact USB admission fails, preserving current-owner and stale-generation checks.
- Reset failed USB admission state so deliberate Retry USB can request access again.
- Cover permission delivery and denial, equal-but-distinct device-name cleanup, retry and stale callback protection on Android API 32 and 34.
- Applies to saved Android Auto USB mode and wireless-to-USB Switch. Software regression tests pass; physical permission prompts and sustained projection still require vehicle confirmation.
- No companion update is required for this car-side correction. CarPlay permission handling and saved connection modes are unchanged.

### CarPlay vehicle data
- Discover each EV property's actual HAL change mode instead of inferring it from the requested sensor rate.
- Permit stable STATIC/ONCHANGE event timestamps only while real status reads or events keep the exact registration live; retain existing age limits for continuous or unknown modes.
- Revalidate supported stable-source properties on the existing serialized vehicle-data lane and promptly revoke unavailable/null observations. Retain actual usable capacity requirements and do not substitute nominal capacity.
- Vehicle change-mode confirmation and Apple Maps EV recognition remain unverified.

### CarPlay microphone diagnostics
- Add bounded exact-recorder input-route, client-silenced, permission and global-mute receipts to distinguish capture policy from uplink delivery.
- Keep OS queries on one zero-backlog process worker with at most three attempts per capture and fence late results at close.
- Export only finite sanitized metadata, not raw audio or device identities. No microphone source/rate change or claim that Siri silence is fixed.

## 0.1.518

### CarPlay audio negotiation
- Add permission-gated, independently qualified 24 kHz mono PCM microphone input for default, phone and voice-recognition streams, alongside existing Opus support.
- Use the negotiated capture rate, sealed RTP transmission and exact microphone retirement; reject malformed input formats and stream declarations.
- Validate authenticated audio packet headers and payloads before allowing microphone activation.
- Export bounded microphone format, capture and transmission diagnostics in uploaded logs.
- Addresses a wired input-format incompatibility identified in representative iOS firmware. Actual phone audio routing, navigation-volume selection, calls and Siri still require vehicle confirmation; this release does not claim those issues resolved.

### Video defaults and guidance
- Fresh CarPlay settings use Automatic codec (H.264 plus decoder-qualified HEVC) and automatic 1440p-class detail, retaining bounded lower-detail fallbacks.
- Preserve existing saved codec, resolution and manual-mode choices; invalid codec data falls back to H.264.
- Recommend Automatic codec with 1440p for manual setup and clarify protocol-specific video and curved-screen guidance.

### Distribution
- Deliver the same runtime revision and version to OpenAutoLink and OpenAutoLink Test Group 2, with separate package identities and tester lists.
- No Android companion update is required for these receiver changes.

## 0.1.517

### Display controls
- Keep floating controls inside the available projection area when switching between fullscreen and visible system UI.
- Recover previously saved off-screen positions automatically, without clearing settings or phone trust.
- Preserve dragged positions across layout changes while keeping untouched controls in their normal stack.

### CarPlay audio
- Correct output-purpose attributes for admitted alternate/navigation, phone, assistant and alert audio; preserve the existing media path.
- Add bounded audio-owner and device-wide playback-route diagnostics to distinguish OAL playback from other vehicle audio sources.
- These corrections do not yet establish the cause or resolution of the reported GM navigation-volume behavior. Vehicle confirmation is still required.

### Documentation
- Showcase CarPlay Dashboard in fullscreen and with the vehicle system bar visible.

## 0.1.516

### Phone projection
- Add native USB Apple CarPlay alongside wireless/WPP and USB Android Auto in the existing OAL application.
- Provide independent normal connection modes. USB phone attachment during projection offers Switch / Stay here; a takeover is temporary and does not change saved modes.
- Provide Retry USB recovery and guarded, awaited retirement of the previous projection owner.
- Support qualified H.264/HEVC video, two-contact gestures, audio and media/artwork metadata through the existing vehicle host.
- Add window-aspect fitting for standard detail tiers and independent manual control-safe calibration in the actual projection rectangle.
- Prefer H.265 and 1440p-class Android Auto Auto tiers while retaining saved/manual choices.

### Reliability and security
- Validate binary-plist trailer dimensions and object bounds before allocation; bound decoding and reject cyclic references.
- Retain exact resources across cancellation and teardown failure; acknowledge receiver retirement only after media owners exit.
- Preserve independent Android Auto preferences, explicit saved CarPlay disable choices and malformed-storage fail-closed behavior.
- Keep private accessory credentials out of Git and public GitHub artifacts. Maintainer Play builds inject them locally; other builders provide their own compatible identity.
- Include the CarPlay receiver in CI and verify public APKs contain no private accessory assets.

### Availability and limitations
- USB CarPlay is supported. Wireless CarPlay remains a development option and is not working in the maintainer's vehicle.
- Music playback quality and cluster route guidance remain under refinement; vehicle behavior varies by platform and phone.
- USB handoff, safe calibration and system-bars-visible behavior require continued vehicle validation. Frame-rate settings are caps, not sustained-rate guarantees.
- OAL is not an Apple-certified product. See the README and authentication/build policy for requirements and limitations.
