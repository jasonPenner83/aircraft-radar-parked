# Road Trip

A road trip companion for the truck's screen. It runs beside Google Maps: Google Maps gives the
turn-by-turn, Road Trip shows the whole drive and speaks up when something matters.

It's a Car App Library app in the navigation category, so unlike the parked apps it works while driving.

- **Route map** coloured by the weather you'll meet: blue is fine, amber needs care, red is bad
  (freezing rain, heavy or blowing snow, near-zero visibility, dangerous wind).
- **Timeline** along the bottom with the time, sky and temperature for each part of the drive at the
  hour you'll be there. The cloud button swaps to the weather there right now.
- **Arrival**: time in the destination's own time zone, conditions then, and the 12 hours after.
- **Stops**: fuel planned from tank size, fuel use and what's in the tank, always above a reserve;
  breaks on a set interval, combined with fuel when they fall close together.
- **Nights and deadlines**: mark a stop as overnight and set when you need to arrive. The last
  morning's start is worked back from that time with half an hour in hand (10 AM at the latest), and
  the plan shows how much time is to spare. Without a night on the way it shows when to leave.
- **Pace meter**: speed against the posted limit, and what the extra speed buys over the rest of the
  drive: minutes saved, fuel cost, and whether it forces another fuel stop.
- **Reminders** for fuel, breaks and bad weather ahead pop up over whatever is on the car screen.

## Use

1. On the phone, search for a place, or in Google Maps open a place, tap Share and pick **Plan road trip**.
   Directions work too: share them from Google Maps and their stops and dragged points come along. The
   road between those points is worked out again here, so drag the route where you care which way it goes.
   Google doesn't document that link format.
   Or use **Add a stop**; tap a stop of yours to sleep there, navigate to it or remove it.
   Tap a planned fuel or break stop to skip it.
2. Check **Fuel** and **Leave**, and set the truck's numbers once under **Settings**.
3. Tap **Start drive**, then **Open in Google Maps** to get turn-by-turn with the same stops.
4. Tap the fuel button on the car screen (or **Filled up** on the phone) after filling.

Parked for an hour and a half at an overnight stop, the drive pauses itself. Tap **Start drive** in the morning.

On the car screen, **Ahead** lists what's coming; tap a planned stop to skip it or open it in Google Maps.

## How the numbers work

- Speed and fuel: Natural Resources Canada says 120 km/h burns about 20% more than 100 km/h. The app
  uses `(12000 + v²) / 22000`, which is constant rolling drag plus air drag that fits that figure.
- The pace meter compares against holding the posted limit, only on stretches posted 80 km/h or more.
- Arrival times use normal road speeds plus the planned stops. There's **no live traffic** and no road
  closures; Google Maps has those.
- Fuel level comes from the truck if Sync 3 shares it. Otherwise it's estimated from distance and speed,
  and corrected whenever Home Assistant passes on the truck's own reading (see below).
- For a trip more than 12 hours away the plan assumes a full tank at the start, whatever is in it today.
- A skipped break counts as taken, so the next one is timed from there.
- A stop of ten minutes counts as a break.

## Fuel level from Home Assistant

A Ford integration in Home Assistant knows the tank level, a little late: the truck reports around key on
and key off. An automation sends it to the phone through the companion app, so Road Trip needs no login
and no VPN:

```yaml
action: notify.mobile_app_<phone>
data:
  message: command_broadcast_intent
  data:
    ttl: 7200  # a late reading is still useful after a dead zone
    priority: high
    intent_package_name: com.jason.roadtrip
    intent_action: com.jason.roadtrip.FUEL
    intent_extras: "pct:{{ level }},at:{{ reported_at_epoch_seconds }}"
```

## Data

All free and keyless, for personal use. Routes and limits: Valhalla and OSRM hosted by FOSSGIS.
Stations, rest areas, towns: OpenStreetMap through Overpass, or Photon by komoot when Overpass is busy.
Search: Photon. Weather:
Open-Meteo. Map tiles: OpenStreetMap, fetched only for what's on screen and kept 7 days, as their
[policy](https://operations.osmfoundation.org/policies/tiles/) requires.

## Build

The "Road Trip Build" workflow tests, builds, signs and publishes to the `trip-latest` release. First
install: **KingInstaller + Shizuku**, as with the other apps.

`LIVE=1 ./gradlew :trip:testDebugUnitTest --tests '*LiveTest*'` plans a real trip on the public servers.
