# Aircraft Radar

A live radar of the aircraft around you, for the phone and for the truck's screen as an
Android Auto 18.3+ **parked app** (full screen while parked, like YouTube).

- Radar scope with a rotating sweep, range rings, and each aircraft drawn pointing along its track,
  coloured by altitude (orange low → violet at cruise), with a trail and a one-minute vector.
- Tap a plane for details: photo, route (from → to, distance to go, rough ETA), airline, type,
  registration, altitude, speed, vertical speed, distance and bearing from you, squawk
  (emergencies flash red).
- Airports on the scope (big ones always, smaller ones as you zoom in; real runway layouts under
  30 nm). Tap one for its weather (METAR, flight category), runways, radio frequencies, low traffic
  within 10 nm, and a **Listen to ATC** button that opens LiveATC for that airport on the phone.
- `+` / `−` (or pinch, or double-tap) for range 2–250 nm. `N`/`T` = north up / track up.
  `⛶` hides the system bars (that's what removes the Android Auto bar). `⟳` checks for updates.
- Driving cover uses the truck's own speed from aa-proxy-rs on the Pi (`GET http://10.0.0.1/speed`, needs `collect_speed = true`). No speed reading means parked, so the radar stays up. The phone's GPS only places the radar.

Data: live positions from [airplanes.live](https://airplanes.live/api-guide) (fallback
[adsb.lol](https://api.adsb.lol)), routes/photos/owners from [adsbdb](https://www.adsbdb.com).
Airports, runways and frequencies from [OurAirports](https://ourairports.com/data/) (public
domain, rebuilt with `tools/make_airport_data.py`), weather from
[aviationweather.gov](https://aviationweather.gov/data/api/), ATC audio by
[LiveATC.net](https://www.liveatc.net). All free for personal, non-commercial use, no keys.

## How it shows up in Android Auto

Same recipe as the Parked Video test app:
`CAR_LAUNCHER` intent filter next to the phone `LAUNCHER` on the main activity, and
`android:appCategory="video"`. Needs Android 15+ and Android Auto 18.3+.

## Install / update

GitHub Actions builds every push and publishes `main` to the
[`radar-latest`](../../releases/tag/radar-latest) release. Every build is signed with
`ci/debug.keystore` (the build fails if not), so updates install over each other.

1. First time: install `AircraftRadar.apk` with **KingInstaller + Shizuku** (Android Auto only
   lists sideloaded apps whose installer record is the Play Store).
2. Open it once on the phone and allow location.
3. Later: tap `⟳` in the app. It downloads the new build and installs it through Shizuku with
   the Play Store installer record, no uninstall needed.

## Also in this repo

- [Road Trip](trip/README.md): route weather, fuel and break stops, and a pace meter for long drives.
