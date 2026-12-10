# Network (PC)

Desktop version of the Network app (Windows, Linux, macOS). Kotlin + Compose Desktop.

* Talks to the phone app (update the phone app to the matching version) and other PCs over the **local network**
  (same Wi-Fi, a phone hotspot, or cable). No internet needed.
* Received files are saved in `~/Networkapp/<Group>/<Subgroup>/`.
* Push to GitHub: the **Build PC app** workflow produces portable apps and installers (artifacts of each run).

## Extras
The **Extras** tab holds features that don't need their own tab: **Media group** (formerly Audio rooms), **Calls** and **Friends**.

## Calls
Extras → Calls lists everyone you can reach right now, directly or through other people's phones/PCs, with a call button
(also on Friends and in private chats). **Make calls ring** on: incoming calls ring and wait for Answer. Off: they connect at once.
Voice is 16 kHz ADPCM (~8 KB/s each way), routed hop by hop through the mesh, so it works over Wi-Fi and Bluetooth links alike.

## Sharing several files
Me → *Share files with Network* lets you pick several files (Ctrl/Shift-click). They all go in **one** QR code / link; one scan gets them all.

## Media group (audio rooms)
Extras → Media group → create or join one → *Choose audio & play for everyone*.
The audio is converted to small ADPCM blocks and streamed in packets. The first part (10% or 1 MB, whichever is less) goes to everyone first;
when every device has confirmed it, a start time at least 16 s away is set and the rest keeps streaming in while it plays.
This PC can start MP3, WAV and OGG files (and plays whatever a phone starts). Starting a *video* is phone-only.

## If devices don't find each other
1. Phone and PC must be on the same network. Guest Wi-Fi and some routers isolate devices; a phone hotspot always works.
2. Windows: Me tab → **Allow Network through Windows Firewall** (or allow the app on *Private* networks when Windows asks).
3. Linux: allow ports `47631/tcp` and `47632/udp` (e.g. `sudo ufw allow 47631/tcp && sudo ufw allow 47632/udp`).
4. Last resort: Me tab → **Connect to a device by address** and type the phone's Wi-Fi IP (or the PC's IP on the phone).

## Groups
Group screen → **Settings**: accept incoming files automatically (off by default, otherwise each file shows Accept / Decline in the Files tab),
share the group's chat history (members accept it from the group chat), and leave the group.
Me tab → **Connection log** shows what the connection layer is doing.

## Bluetooth

The PC talks to phones over classic Bluetooth (RFCOMM) when there is no shared Wi-Fi. Pair the PC and the phone once in the system Bluetooth settings: paired devices are tried first and need no scanning.
The connection log (Me > Connection) lists every Bluetooth device the PC has heard nearby (phones, headphones, watches, ...), whether or not it runs Network, plus the reason for any failed connection attempt.
