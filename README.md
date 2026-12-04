# SPORTCAM PRO
Android landscape MVP for match scoreboard control.

## Current MVP
- Editable home/away team names
- Score increment/decrement
- Match timer start, pause, resume, manual time setting and reset
- First/second-half toggle
- Screen kept awake during match

## Build
GitHub Actions builds a debug APK on every push to main and on manual dispatch. The APK is uploaded as the workflow artifact `SPORTCAM_PRO_APK`.

## Not yet implemented
Camera ingestion/control (GoPro HERO11, Insta360 X3, UVC), YouTube Live OAuth/broadcast, logo import, and 15-second pre-event highlight buffer. These require camera SDK integration, permissions, device testing and streaming pipeline validation. The current APK is a scoreboard MVP, not the complete livestreaming product.
