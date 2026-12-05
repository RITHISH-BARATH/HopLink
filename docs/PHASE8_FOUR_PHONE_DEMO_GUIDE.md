# Phase 8: Four-Phone Offline Multi-Hop Demo Guide (`A → B → C → D`)

This guide walks your team through demonstrating **real 4-phone multi-hop offline messaging** (`Phone A → Phone B → Phone C → Phone D`) and genuine end-to-end delivery acknowledgement return (`Phone D → Phone C → Phone B → Phone A`) with **zero internet**.

---

## 1. Pre-Demo Phone Setup (All 4 Phones Offline)

1. Install the exact same `app\build\outputs\apk\debug\app-debug.apk` on all four physical Android phones (**Phone A**, **Phone B**, **Phone C**, **Phone D**).
2. On **all 4 phones**, turn **Airplane Mode ON** so judges can clearly see there is **no cellular data and no internet Wi-Fi**.
3. While still in Airplane Mode, turn **ON**:
   - **Bluetooth** (ON)
   - **Wi-Fi** (ON — not connected to any router; Nearby Connections uses local Wi-Fi Direct / WLAN radio alongside Bluetooth)
   - **System Location switch** in Quick Settings if any phone runs **Android 8–12 (API 26–32)**. *(Not needed on Android 13–15.)*
4. Launch **HopLink** on each phone and complete **Onboarding** with clear names:
   - Phone 1: `Phone A`
   - Phone 2: `Phone B`
   - Phone 3: `Phone C`
   - Phone 4: `Phone D`
5. Open the **Settings** tab on each phone and note each phone's 8-character **Short `#Tag`** (e.g., `#a1b2c3d4`).

---

## 2. Configure the Linear Chain (`A ↔ B ↔ C ↔ D`) for Same-Table Demos

When all 4 phones sit on the same presentation table, Bluetooth/Wi-Fi range (`10–30 meters`) would normally allow Phone A to connect directly to Phone D in 1 hop. HopLink's **4-Phone Demo Neighbor Filter** restricts which immediate neighbors each phone may exchange packets with while keeping **100% real phone-to-phone Nearby radio transfers**.

### Step 2A — Connect Adjacent Pairs on the `Nearby` Tab
1. On all 4 phones, open **Nearby**, tap **Grant Permissions**, and tap **Start Advertising & Discovery**.
2. Connect the 3 adjacent links **one pair at a time**, verifying the **4-digit authentication code** on both screens before tapping **Accept**:
   - **Link 1 (`A ↔ B`)**: On `Phone A`, tap **Connect** next to `Phone B` → verify 4 digits match → tap **Accept** on both `Phone A` and `Phone B`.
   - **Link 2 (`B ↔ C`)**: On `Phone B`, tap **Connect** next to `Phone C` → verify 4 digits match → tap **Accept** on both `Phone B` and `Phone C`.
   - **Link 3 (`C ↔ D`)**: On `Phone C`, tap **Connect** next to `Phone D` → verify 4 digits match → tap **Accept** on both `Phone C` and `Phone D`.
   *(Even if an extra link like `A ↔ D` is connected, Step 2B blocks direct packets across non-adjacent phones!)*

### Step 2B — Enable Demo Neighbor Filter in `Settings`
Open **Settings** → turn **4-Phone Demo Neighbor Filter** **ON** on each phone and check **only** its allowed immediate neighbor(s):

| Phone | Optional Role Chip | Check Allowed Neighbor(s) |
| :--- | :--- | :--- |
| **Phone A** | `Phone A (select B only)` | Check **`Phone B`** only |
| **Phone B** | `Phone B (select A & C)` | Check **`Phone A`** and **`Phone C`** |
| **Phone C** | `Phone C (select B & D)` | Check **`Phone B`** and **`Phone D`** |
| **Phone D** | `Phone D (select C only)` | Check **`Phone C`** only |

---

## 3. Discover `Phone D` Across 3 Radio Links (`PEER_ANNOUNCE`)

1. On **Phone D**, tap **Broadcast Presence Across Allowed Neighbors** in **Settings** (or tap **Announce** on the **Chats** tab).
2. Watch `Phone D`'s `PEER_ANNOUNCE` propagate `D → C → B → A`:
   - On **Phone C** (`Chats` tab): `Phone D` appears under **Direct Peers (1 Link)**.
   - On **Phone B** (`Chats` tab): `Phone D` appears under **Mesh Peers (Multi-Hop Reachable)** showing **`1 relay hop(s) (2 links)`**.
   - On **Phone A** (`Chats` tab): `Phone D` appears under **Mesh Peers (Multi-Hop Reachable)** showing **`2 relay hop(s) (3 links)`** via `Phone B`!

---

## 4. Send Multi-Hop Message (`A → B → C → D`) & Verify Return ACK (`D → C → B → A`)

1. On **Phone A** (`Chats` tab), tap **Message** next to `Phone D` (`2 relay hops / 3 links`).
2. Notice the header confirms: `#<D-tag> • Multi-hop (2 relay hop(s) / 3 links)`.
3. Type an ordinary text message (e.g., `"Hello Phone D from Phone A — zero internet!"`) and tap **Send**.
4. Observe the real-time status progression on **Phone A**:
   - `Sending...` → `Sent to peer` (handed off to `Phone B`) → `Relayed` (`Phone B` confirmed forwarding to `Phone C`) → **`Delivered ✓`** (set **only** after `Phone D` receives the message and `Phone D`'s genuine `ACK` travels back `D → C → B → A`!).
5. Inspect the message metadata on **Phone A** and **Phone D**:
   - **Phone D's incoming bubble**: shows the exact same `id:<8-char packetId>`, **`hop:2`**, and **`ttl:3`** (decremented from `5 → 4` at `B` and `4 → 3` at `C`).
   - **Phone A's outgoing bubble**: shows **`Delivered ✓`** and **`ackHop:2`** (proving the return `ACK` also traversed 2 intermediate relays / 3 links!).
6. Open the **Status** tab on all 4 phones to show judges the live proof:
   - **Phone B & Phone C (`Multi-Hop Routing Counters`)**: `Packets Relayed` incremented for `PEER_ANNOUNCE`, `TEXT`, and `ACK` — while **Phone B and Phone C's `Chats` tabs remain empty** (intermediate relays forward packets without storing other users' private chats).
   - **Packet Activity (Payload-Redacted)**: shows every `Sent`, `Relaying`, `Delivered TEXT`, `Verified ACK`, and `Dropped: DUPLICATE` event with `packetId`, `hop`, and `ttl`, while **never** exposing the message text.

---

## 5. Bonus Verifications (Store-and-Forward & Room Persistence)

1. **Store-and-Forward Test**:
   - Temporarily tap **Disconnect** between `Phone C` and `Phone D`.
   - Send a second message from `Phone A` to `Phone D`.
   - Observe `Phone A` transitions to `Relayed` (it reached `Phone B` → `Phone C`), and **Phone C's `Status` tab** shows **`Buffered Relay Queue (store-and-forward): 1`**.
   - Reconnect `Phone C` and `Phone D` on the **Nearby** tab → `Phone C` automatically flushes the buffered packet to `Phone D`, `Phone D` displays the message, and `Phone A` updates to **`Delivered ✓`**!
2. **Room SQLite Restart Persistence Test**:
   - Swipe **HopLink** away from Recent Apps (force-close) on `Phone A` and `Phone D`, then reopen **HopLink**.
   - Verify all conversations, messages, `Delivered ✓` statuses, and peer display names reload intact from `hoplink.db` with zero duplicates.
