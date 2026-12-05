# Phase 3: Two-Phone Offline Physical Test Guide & Security Notes

This guide walks your team through testing real phone-to-phone discovery, 4-digit authentication, `endpointId ↔ nodeId` identity handshake, and clean disconnection/reconnection **with zero internet**.

---

## 1. Preparing Two Physical Android Phones (Zero Internet)

1. Install the debug APK on **Phone A** and **Phone B** (`.\gradlew.bat :app:installDebug` or **Run 'app'** in Android Studio).
2. Put **both phones in Airplane Mode** (turns off Mobile Data + internet Wi-Fi).
3. While still in Airplane Mode, manually turn **ON**:
   - **Bluetooth** (ON)
   - **Wi-Fi** (ON — do **not** connect to any internet router; Google Nearby Connections uses Wi-Fi Direct / local WLAN radio alongside Bluetooth).
   - **Location switch in Quick Settings** (required by Android OS on **Android 8–12 / API 26–32** for local Bluetooth/Wi-Fi scanning; not required on Android 13–15).
4. Open **HopLink** on both phones:
   - Enter distinct display names on the Onboarding screen (e.g., `Phone A` and `Phone B`) and tap **Continue**.
   - Open the **Status** tab on each phone and note each phone's permanent **Persistent Node ID** (`nodeId`).

---

## 2. Step-by-Step Discovery & Connection Test

1. On **both phones**, switch to the **Nearby** tab.
2. Tap **Grant Permissions** on each phone and approve the Android system permission prompts:
   - *Android 13–15*: Nearby devices (Bluetooth + Nearby Wi-Fi Devices).
   - *Android 12*: Nearby devices + Precise Location.
   - *Android 8–11*: Location.
3. Tap **Start Advertising & Discovery** on **Phone A** and **Phone B**:
   - Verify both phones show `Advertising: Active • Discovering: Active`.
   - Within 2–10 seconds, Phone A will list `Phone B #<8-char tag>` under **Discovered Nearby**, and Phone B will list `Phone A #<8-char tag>`.
4. **Initiate connection from ONE phone only** (to avoid simultaneous connection-request collisions):
   - On **Phone A**, tap **Connect** next to `Phone B`.
   - Notice the button immediately changes to `Requesting...` (preventing duplicate clicks).
5. **Verify the 4-Digit Authentication Code**:
   - Both **Phone A** and **Phone B** will pop up the **Confirm Peer Connection / Incoming Peer Request** dialog displaying a 4-digit code (`ConnectionInfo.authenticationDigits`).
   - Confirm visually that all **4 digits match identically** on both phones.
   - Tap **Accept** on Phone A → verify Phone A shows `Waiting...` (it does **not** falsely claim Connected yet!).
   - Tap **Accept** on Phone B → Google Nearby confirms `STATUS_OK`, both phones automatically exchange their `HELLO` handshake frames, and both phones move each other into **Connected Peers (1)** displaying the full verified `nodeId`.

---

## 3. Testing Reject, Disconnect & Reconnect (`endpointId` vs `nodeId` Separation)

1. **Disconnect test**:
   - On **Phone A**, tap **Disconnect** on Phone B's card.
   - Verify **both phones** immediately remove the active connection (`Connected Peers (0)`) and move the peer into **Previously Connected (1)** with its original `nodeId` preserved.
2. **Reconnect with new `endpointId` test**:
   - Tap **Restart Scan** on Phone A (or wait a few seconds for rediscovery).
   - Notice Nearby Connections assigns a **brand-new random `ep:<endpointId>`** to Phone B.
   - Tap **Connect**, verify the new 4-digit code, and tap **Accept** on both phones.
   - Verify `EndpointRegistry` binds the new `endpointId` back to the **exact same `Verified Node ID`** as before.
3. **Rejection test**:
   - Disconnect, tap **Connect** again, and tap **Reject** on Phone B.
   - Verify neither phone shows Connected and Phone A displays `Connection rejected by Phone B`.

---

## 4. Honest Security Architecture & Limitations

- **Link Authentication**: HopLink uses `ConnectionInfo.authenticationDigits` with mandatory human **Accept / Reject** confirmation on both devices so nearby strangers cannot silently attach without visual 4-digit verification.
- **Link Encryption vs. End-to-End Encryption**:
  - Google Nearby Connections encrypts each direct 1-hop Bluetooth/Wi-Fi Direct link between two connected phones.
  - **Limitation**: HopLink does **not** currently implement application-layer end-to-end encryption (E2EE) or cryptographic node-ID signatures. Once multi-hop relaying is enabled in Phase 5 (`A → B → C → D`), intermediate relay phones (`B` and `C`) can technically inspect packets in memory while forwarding them, and `nodeId`s in `HELLO` / `MeshPacket` are self-asserted UUIDs rather than public-key fingerprints.
- **Data Minimisation & Log Hygiene**:
  - No phone numbers, emails, contacts, GPS coordinates, or central accounts are collected.
  - Android backup is disabled (`android:allowBackup="false"`).
  - `NearbyConnectionsTransport` and `MeshPacket.toString()` never log payload contents.
