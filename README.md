# CallApp (Prototype)

This is a minimal prototype Android app that demonstrates peer discovery on the same Wi‑Fi network using multicast and a simple UDP audio stream between devices.

Quick notes:
- Build with Android Studio (open the `call` folder).
- Requires `RECORD_AUDIO` and `INTERNET` permissions.
- Run the app on two devices connected to the same Wi‑Fi. Tap `Start Discovery` on one or both. When a peer IP is shown, tap `Start Call` to stream microphone audio to that peer.

Limitations and next steps:
- This is a proof-of-concept. For production, use WebRTC (recommended) or SIP.
- Add NAT traversal, signaling, audio codecs, jitter buffering, and security (DTLS/SRTP).
