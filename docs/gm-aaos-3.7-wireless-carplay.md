# Wireless CarPlay on GM AAOS 3.7

Wireless CarPlay worked over IPv4 when the receiver assigned a reachable port to **each** connection. Changing only the control port got the phone through authentication once, but the event channel never connected. The **GM AAOS 3.7** preset reproduces the successful Custom assignments.

The profile was derived from testing on a 2025 Chevrolet Silverado running GM AAOS 3.7 (Android 12) with one iPhone running iOS 27.3.1 on December 26–27, 2026. The comparison vehicle was a Blazer EV running AAOS 14. Other software versions and vehicles may behave differently.

## Reproduce the working setup

1. While parked, enable the vehicle hotspot, pair the iPhone with GM Bluetooth and configure OAL for wireless CarPlay on the car hotspot.
2. Under **Settings → Connection → Advanced connection settings**, select **GM AAOS 3.7**. The preset only changes port assignments.
3. Under CarPlay’s **Manual network** settings, select **IPv4** for **Address family** and enter `br0` in **Network interface**. The tested 2025 Silverado required this manual change from `ap_br_swlan0` for wireless CarPlay to connect. On other vehicles, use the interface that serves the hotspot.
4. Select **Bluetooth media fallback** under **Settings → Audio → CarPlay → Car hotspot audio**. Enable media audio for the phone, select Bluetooth in GM Audio and confirm playback before launching projection. This sequence worked in the test.
5. Save changes and reconnect. Check for video and audible playback separately. Stop other receivers or diagnostic listeners before testing.

| Function | Transport | Port | Evidence |
|---|---|---:|---|
| Control | TCP | 5000 | Phone connected and authenticated |
| Events | TCP | 5001 | Event channel connected |
| Video | TCP | 6030 | Video frames rendered |
| iAP2 tunnel | TCP | 30515 | Runtime authentication completed |
| Timing | UDP | 5020 | Bound during successful SETUP |
| Keepalive | UDP | 6000 | Bound during successful SETUP |
| Audio data | UDP | 6003 | Tester received traffic, unused in Bluetooth mode |
| Audio control | UDP | 6011 | Tester received traffic, unused in Bluetooth mode |
| Buffered audio | TCP | 0 | OS allocation if requested, unused in Bluetooth mode |

Only four TCP ports received the tester payload on IPv4. The four active CarPlay TCP roles use all of them. There is no confirmed spare for buffered audio. Direct Android Auto WPP tries the same four ports in the order `5000, 5001, 6030, 30515`. That choice is based on TCP delivery measurements. Android Auto projection on this preset remains unverified.

## Where the earlier attempts stopped

| Attempt | Last confirmed milestone | What the comparison showed |
|---|---|---|
| GM EV AAOS preset on GM AAOS 3.7 | Bluetooth identification and MFi authentication succeeded. OAL could not bind TCP 7000. | The tester also failed to bind TCP 7000 on both families. Its owner was not established. |
| IPv4 control 7011, other roles automatic | OAL bound 7011 and sent StartSession. No control accept was logged in the next 77 seconds before capture ended. | The tester received traffic on IPv6 TCP 7011 only. Secondary ports had not been allocated yet. |
| IPv4 control 5000, other roles automatic | The phone connected and authenticated. OAL replied to SETUP with event TCP 44897, timing UDP 40928 and keepalive UDP 41164. Control closed about 30 seconds later. | No event connection was recorded. All three ports missed the IPv4 test and received the IPv6 test. The phone never requested the type 130 iAP2 tunnel or type 110 screen stream. |
| IPv4 fixed assignments above | Two successful sessions in the 12:56 capture and two in the 15:54 capture, including a reconnect after saving settings. | OAL established control, event, tunnel and video on GM AAOS 3.7 without changing IP family or Bluetooth protocol. |

A successful local bind says that Android allocated the socket. The phone must also be able to reach it. Ordered fallback handles a failed local bind. It cannot detect a silent network path after a successful bind.

## Network measurements

On December 27, 2026, a Mac connected to each vehicle’s hotspot sent test payloads to sockets opened by a separate AAOS app on the head unit. Each vehicle had one run per address family (IPv4 and link-local IPv6), covering TCP and UDP ports 1–65535 once each. The four complete runs total 524,280 cases. Earlier targeted and partial tests are excluded.

The Mac skipped sockets that Android could not bind. **Received** means the app confirmed the exact payload within 1,000 ms. **No arrival** means the socket bound but the app did not confirm delivery by that deadline. Ranges are inclusive.

| Vehicle | Family | Protocol | Bind failed | No arrival | Received | Ports with confirmed delivery |
|---|---|---|---:|---:|---:|---|
| Silverado | IPv4 | TCP | 1,026 | 64,505 | **4** | 5000–5001, 6030, 30515 |
| Silverado | IPv4 | UDP | 1,026 | 64,505 | **4** | 5020, 6000, 6003, 6011 |
| Silverado | IPv6 | TCP | 1,024 | 31 | **64,480** | See ranges below |
| Silverado | IPv6 | UDP | 1,026 | 0 | **64,509** | 1024–5227, 5229–5352, 5354–40278, 40280–65535 |
| Blazer EV | IPv4 | TCP | 1,024 | 64,503 | **8** | 1935, 5000–5001, 6030–6031, 7000, 30514–30515 |
| Blazer EV | IPv4 | UDP | 1,027 | 64,503 | **5** | 5020, 6000, 6003–6004, 6011 |
| Blazer EV | IPv6 | TCP | 1,024 | 64,507 | **4** | 5001, 6030–6031, 7000 |
| Blazer EV | IPv6 | UDP | 1,026 | 64,504 | **5** | 5020, 6000, 6003–6004, 6011 |

<details>
<summary>Silverado IPv6 TCP ports with confirmed delivery</summary>

1024–1091, 1093–6999, 7001–26049, 26052–26055, 26057, 26060, 26063–26064, 26066–26067, 26069–26074, 26076–26077, 26079–26083, 26086–26087, 26089, 26092–26093, 26096–26097, 26099, 26101, 26103, 26108–26109, 26111–64652, 64654–64663, 64665–64683, 64685–64690, 64692–65535

</details>

On the Silverado, the app received IPv6 payloads on 64,480 of 64,511 bound TCP sockets (99.95%) and all 64,509 bound UDP sockets (100%). The 31 TCP timeouts do not establish persistent failures. A bind failure alone cannot identify the socket owner.

### What this means for OAL

**Silverado — GM AAOS 3.7 over IPv4 with Bluetooth media fallback.** The four fixed TCP and four UDP assignments above account for every confirmed IPv4 delivery. The phone sessions confirmed projection with Bluetooth playback. There was no confirmed spare TCP port for buffered audio.

**Blazer EV — GM EV AAOS over IPv4.** The preset’s control port and shared pools match all eight TCP and five UDP deliveries. IPv6 delivered on the same five UDP ports but only four TCP ports. TCP 5000, used for events in the IPv4 setup, received no IPv6 payload. Keep the existing IPv4 pools so concurrent streams can allocate available sockets.

OAL shares one UDP audio control socket across concurrent hotspot audio streams. Timing, keepalive, shared audio control and two audio data sockets together require five UDP ports. The Blazer’s IPv4 results cover that combination. The Silverado’s four confirmed IPv4 UDP ports leave room for only one audio data socket in that configuration.

**IPv6 remains experimental for the Silverado.** [CarHotspotPorts.plan](../app/src/main/java/com/openautolink/app/carplay/CarHotspotPorts.kt) currently requires IPv4 for car-hotspot CarPlay.

**Link-local IPv6 is a candidate for a future Android companion app.** A phone trial would need to verify discovery on the hotspot interface, authenticated and encrypted communication, and reconnection after network changes, sleep and background operation. The Mac tests did not validate simultaneous dual-stack binding, phone behavior, or consistency across ignition cycles, vehicles or firmware versions.

See [wireless port profiles](../README.md#wireless-port-profiles) and [diagnostic milestones](troubleshooting.md#wireless-carplay-connects-briefly-or-shows-a-blank-screen).
