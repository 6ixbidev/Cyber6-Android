# scanner/ (placeholder)

In v0.1 the endpoint scanner lives inside the app module
(`app/src/main/java/com/cyber6/client/ScannerActivity.kt`), launched
from a WireGuard profile's detail page and bound to that profile.
It is a UDP reachability pre-filter only — the full cryptographic
(WireGuard Noise) handshake scanner will be extracted into this
module in a later version.
