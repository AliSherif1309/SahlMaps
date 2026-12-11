# Sahl Maps · خرائط سهل

A calm, ad-free, bilingual (**Arabic & English**) Android & **Android Auto** navigation app crafted in Sahl's **Emerald & Gold** design language.

## Highlights

- **Emerald & Gold Vector Maps (MapLibre Native)**: Custom **Doha Dusk** (dark) and **Daylight Cream** (light) themes rendered over free OpenFreeMap vector tiles.
- **Live Traffic & Traffic-Aware Routing (TomTom)**: Real-time traffic flow tiles, color-coded congestion segments (green / amber / red), live traffic delay badges, and automatic off-route rerouting.
- **Native Android Auto Support**: Built on the Android for Cars App Library (`androidx.car.app`) with a live MapLibre `Surface` renderer, `NavigationTemplate` maneuver cards, traffic-colored ETAs, voice/keyboard search, and one-tap **Nearest Mosque** lookup.
- **Sahl Touches**: Bilingual Arabic & English voice guidance (Android TTS), optional **Prayer-Aware ETA** pill (e.g. *Arrives 18 min before Maghrib*), `geo:` URI intent support from Sahl Contacts/Messages, and **Sahl Union** discovery.

## Setup

### 1. Free TomTom API Key (No Credit Card Needed)
1. Create a free account at [developer.tomtom.com](https://developer.tomtom.com/) (2,500 free daily requests).
2. Paste your API key inside **Sahl Maps → Settings**, or pass `TOMTOM_API_KEY` as a GitHub Actions repository secret / `local.properties` entry.

### 2. Android Auto (for GitHub Release APKs)
Android Auto blocks sideloaded APKs by default. Enable it once on your phone:
1. Open **Settings → Connected devices → Android Auto** (or the Android Auto settings screen).
2. Tap **Version** 10 times to unlock **Developer mode**.
3. Open the ⋮ menu → **Developer settings** → enable **Unknown sources**.

## Build & Test

```bash
gradle testDebugUnitTest --no-daemon
gradle lintDebug --no-daemon
gradle assembleDebug --no-daemon
```
