# CarPlay driving-restriction policy

CarPlay always advertises its ordinary driving-restriction capability and writes main-screen limited-UI state for each session. There is no separate CarPlay restriction enable switch or build opt-in. This is an OAL UI-restriction policy, not a literal gear protocol or safety certification.

The single **Always in Park** choice lives in **Settings → Input → Driving restrictions** and is shared by Android Auto and CarPlay, default **OFF**. With it off, Android Auto forwards real vehicle state and CarPlay unlocks eligible main-screen UI only from fresh, valid vehicle Park information. Missing, stale or non-Park gear remains restricted. With it on, Android Auto reports the existing synthetic Park/speed/brake/driving sensor set and CarPlay releases main-screen keyboard/list restrictions even when actual gear is not Park or absent. Use only while safely parked: this disables driving safety restrictions.

Android Auto applies the shared choice live. CarPlay freezes it at the next phone connection, so reconnect after changing it (USB: unplug and reconnect). Actual vehicle data, source/status/timestamps, secondary-screen restrictions and parked-video permissions are unchanged. Its finite reason is `user_override`, never `actual_park`; parked video remains disabled. The explicit shared preference wins over the legacy CarPlay field; only a validated legacy Boolean true supplies fallback when no shared choice has been saved. The retired `drivingRestrictionsEnabled` JSON field is ignored and is not written again.

The recovered policy is described below. Successful restriction-state transmission is not phone-UI or safety-certification evidence.

## Recovered declaration and command

Representative iPhone16,1 firmware 24A446, AirPlaySender:

- `APEndpointDisplayDescriptionCreateWithDisplayInfo` at `0x251964af0` retains the display-info dictionary. Its property getter block at `0x251964e54` maps internal `IsLimitedUI` to **display dictionary** key `limitedUI` at `0x25196535c–0x2519653a4`. It initializes the temporary Boolean to false before `_FigCFDictionaryGetBooleanIfPresent`: absent/unusable initial state does not default to restricted.
- The following branch at `0x2519653a8–0x25196542c` maps `LimitedUIElements` to display dictionary key `limitedUIElements`; absent value is replaced by an empty CFArray. Therefore sending a state command alone is not an adequate declaration policy.
- Resolved CFStrings: `0x276147ba0` = `IsLimitedUI`, `0x276147bc0` = `LimitedUIElements`, `0x2761480a0` = `limitedUI`, `0x2761480c0` = `limitedUIElements`. These distinguish internal capitalized property names from actual lowercase wire keys.
- Existing bounded audit established `_carEndpoint_setLimitedUI` at `0x2519b378c`, outer envelope `{type:"setLimitedUI", params:{...}}`, optional string `params.uuid`, and `params.limitedUI` read with `_CFDictionaryGetInt64`, normalized by nonzero. The implemented bplist value is a real Boolean, not gear4/8 or AA31.
- CarKit `+[CARSessionConfiguration _limitableUserInterfacesFromLimitedUIValues:]` at `0x1c251fd2c` recognizes `softKeyboard`, `softPhoneKeypad`, `nonMusicLists`, `musicLists`, `japanMaps`, and newer keys. OAL explicitly declares the first four only; no Japan/country rule or unknown firmware key is inferred.

Retained evidence files include `limited-declaration-display[-annotated].txt`, `limited-declaration-screen[-annotated].txt`, `limited-declaration-strings.json` and `limited-declaration-decoded-strings.json`; original setter and CarKit evidence remains intact outside the public source tree. No broad new firmware extraction/decompile was required. The declaration disassembly SHA-256 is `7be5bedeff269c7affe17473f2aa25d4ee19bd612433ed75830f39de3cc60bdd`; screen disassembly is `f3f2ab43c2a7850dd629d88f3696ff880dd9861ae76063b5a750e11acbe9708f`.

## Chosen OAL policy, not an OEM calibration claim

When opted in, every advertised main/secondary display starts with `limitedUI=true` and the four explicit limitable UI elements. Main-screen commands name `AirPlayInfoPlist.MAIN_UUID`; an advertised secondary receives its exact `ALT_UUID` and stays restricted even in Park. Omission/default-display fallback is deliberately avoided. This is a conservative OAL lab choice, not proof of country-specific compliance or of secondary-display UI behavior on the owner's phone.

With Always in Park OFF, only actual `GEAR_SELECTION` (`0x11400400`) **Int4 Park** can release main-screen UI. Raw1 Neutral, raw2 Reverse, raw8 Drive, every other/missing/wrong-type value, invalid/unavailable status, absent metadata, inactive subscriptions, non-VHAL source, nonpositive/mismatched registration generation, missing/future timestamps, or expired authority restrict. Neither speed0 nor parking brake nor a derived `driving=false` grants Park privileges.

A new explicit `statusReadElapsedMs` records completion of the existing serialized real `getProperty` lane. The lane now includes GEAR_SELECTION as well as existing EV properties; it verifies gear result property ID and area0, preserves the actual HAL event timestamp, and retains the existing lifecycle/generation/permission/sequence fences. A fresh AVAILABLE ONCHANGE read may confirm an unchanged old Park event without pretending that event just occurred. All other observations need a fresh source timestamp as well as fresh receipt. The local budget is 15 seconds, accommodating the existing five-second read interval; the bridge's 250ms timer restricts after expiry even if upstream stops emitting entirely. A blocked Binder lane cannot keep Park authorized indefinitely.

## Ownership and receipts

Both real USB and wireless runtimes pass the exact session's ready-only writer and freeze the same saved/build policy into `/info`. The ordinary intake's authentication and encrypted-event readiness own delivery; no command is queued before readiness. A readiness edge replays the currently eligible state. In real mode source/status loss or non-Park updates revoke it; the timer handles silence. The writer rechecks Park/source/owner (or this owner's explicit frozen user override) **inside the actual event writer lock**, so a real-mode unlock queued behind another command is clamped to restricted if it expires or loses authority. A clamped write is not acknowledged as an unlock.

StateFlow/latest-value collection is bounded. Successful states deduplicate; failed writes are retried only on a subsequent source-sequence/readiness/desired-policy change, not a busy timer loop. Each bridge owner exports at most64 finite receipts:

`carplay-restriction reason=actual_park limited=false result=transmitted count=1`

Other reason enums: absent, metadata, source, generation, inactive, status, timestamp, stale, not_park, user_override. The count is saturating and means completed local writer bundles, not iPhone reception, UI state, safety certification or transmission of literal gear. Revoke suppresses late receipts nonblockingly. Retirement waits for admitted IO and exact job exit; it does not acknowledge a timeout while old IO remains live. Existing receiver/runtime failed-close retention remains in force.

## Physical acceptance still required

1. Parent alone manages the authorized tablet/car and iPhone. Use a fresh opted-in session; keep EV prediction and parked video out of scope.
2. Require a completed `carplay-restriction` transmission receipt and matching source/generation/status evidence before attributing anything to the bridge. A tablet with no actual VHAL gear source must remain restricted; it is not a Park source. Separately labelled replay fixtures are a different experiment and must not silently rewrite real provenance.
3. In a safely stationary vehicle with actual Park, open a **new** CarPlay Maps destination search and show the software keyboard; verify it accepts a test character. Do not use a cached already-open keyboard as the only discriminator.
4. In a controlled stationary test, remove/invalidate the gear source or select an authorized non-Park/Neutral replay case without moving the vehicle; require `limited=true` and a newly attempted keyboard to be unavailable. Do not ask someone to operate a keyboard while driving. Restore fresh real Park and require reopening the keyboard to work again.
5. Repeat fresh reconnect/readiness, USB and wireless when their actual ingress is available. Confirm secondary display stays restricted if advertised. No secondary display means this part is unexercised, not passed.
6. **Pass:** fresh actual-Park unlock + non-Park/source-loss restriction + reconnect replay all agree with newly exercised phone UI and local completed-write evidence. **Fail:** eligible transmitted transitions disagree with fresh phone UI. **Inconclusive:** no eligible source, no actual event write, stale/cached UI, incomplete reconnect, or no accessible phone interaction. Host AEAD/bplist and ZIP tests cannot upgrade inconclusive to phone-proven.
