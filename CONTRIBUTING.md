# Contributing

Thanks for helping improve lab tooling and documentation.

## We welcome

- Parser compatibility (more DuckyScript commands, layout fixes)
- Reliability fixes for HID timing and USB attach detection
- Setup docs for specific ROMs / gadget tools
- Defensive / mitigation sections tied to the techniques demonstrated

## We do not accept

- Live C2 URLs, credentials, or implants
- Client-specific payloads or ROE material
- Changes whose primary purpose is evading security products outside documented research context

Open an issue before large refactors. Run `./gradlew assembleDebug` under `android_app/` before submitting a PR.