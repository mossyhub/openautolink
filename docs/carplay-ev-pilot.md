# EV data and Apple Maps routing

Open **Settings → EV & routing** to check the car’s battery and remaining range. Android Auto continues to use its existing automatic sharing. Neither reading needs a connected phone or manual calibration.

[Watch the EV and routing settings walkthrough](settings-walkthroughs.md#ev-and-routing).

## Try Apple Maps EV routing

1. Connect CarPlay. **CarPlay EV data** is on by default for eligible vehicle data; a previously saved Off choice stays off.
2. In Apple Maps, add or select the detected vehicle, then preview a route. Look for an estimated battery percentage at arrival. Longer routes may include charging stops.

OAL supplies an approximate charging estimate automatically. Leave **Apple Maps → Advanced** blank unless you want to override it with an **Average DC charging power (kW)** estimate. This is average power into the battery, not peak charger power. **Use automatic** clears the override. Select **Save changes** and reconnect; for USB, unplug and reconnect. Apple Maps may not accept every setup, and changing the estimate may prevent setup or routing. Verify charging stops and allow extra margin. If vehicle data wasn’t available at connection time, reconnect after the readings are available.

To stop sharing, turn **CarPlay EV data** off, save and reconnect. If Apple Maps still lists the vehicle, you can remove it in Maps without changing CarPlay pairing.

**Automatic compact EV contribution** is a separate opt-in in **Diagnostics**. The CarPlay switch does not enable uploads. The optional **Drive Card** is also separate: see [Driver-display settings](secondary-presentation.md).
