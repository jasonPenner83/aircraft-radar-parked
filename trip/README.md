# Road Trip

A road trip companion for the truck's screen. It shows the whole drive, gives turn-by-turn
directions, and speaks up when something matters. It can also run beside Google Maps.

It's a Car App Library app in the navigation category, so unlike the parked apps it works while driving.

- **Route map** coloured by the weather you'll meet: blue is fine, amber needs care, red is bad
  (freezing rain, heavy or blowing snow, near-zero visibility, dangerous wind).
- **Turn-by-turn**: the next turn with its distance, how long until you get there and at what time, with
  planned stops counted in. Spoken with the phone's own voice, on screen only, or off. Close to a turn the
  phone shows a close-up map. Leaving the route gets a new one in about ten seconds.
- **Your own stops**: break, gas, fast food, restaurant, overnight, or just pass through. Each has its own
  length (Settings) that counts in every later time, and a stop of five minutes or more restarts the break clock.
  **Add a stop** lists towns ahead with the time you'd be there, then real places
  around the one you pick, ranked by the minutes they add to the drive. A station next door is pointed out, and
  the tank is filled there when that beats stopping for fuel later.
- **Road reports**: conditions, closures and incidents from Manitoba, Saskatchewan, Alberta and Ontario 511.
  The coloured edge of the route is the road surface, the line itself is the weather, a red triangle is a
  closure. They describe the road now, not when you get there, and refresh every half hour. Reports more than
  two days old are thrown away.
- **Arrival**: time in the destination's own time zone, conditions then, and the 12 hours after.
- **Fuel**: at 30% in the tank a warning shows on the map with the next station. Tap it for the stations ahead: how far, how much
  driving each adds, what's left in the tank on getting there, and whether the tank lasts to the destination. It comes earlier when the last
  station in reach is close, turns red at the reserve (20%), and goes away after filling up or choosing a station. Both levels are in Settings on
  the phone and in the truck. Until a station is chosen, a fill-up the trip needs counts in the arrival time. Settings can plan the fuel stops by itself instead.
- **Against the plan**: the arrival expected when the drive began is kept, through new routes and restarts. The map shows how far ahead or
  behind it the truck is, and how much of that is stops that weren't planned. The morning after a night starts a new one. Saved trips
  show how their last drive went.
- **Nights and deadlines**: mark a stop as overnight and set when you need to arrive. The last
  morning's start is worked back from that time with half an hour in hand (10 AM at the latest), and
  the plan shows how much time is to spare. Without a night on the way it shows when to leave.
- **Truck screen**: laid out like Google Maps, with a full map, the next turn on a green card at the top left, and the time left,
  arrival, speed and limit along the bottom. The Stops button lists every stop
  with its arrival, first planned and now; tap one to change it. The cloud button lists the weather at the stops and any warning areas.
  A warning also shows by itself from 30 km before it starts. The compass button swaps
  track up and north up; on a map that turns, the names printed on it turn too. The whole route is in the menu. Next to Android
  Auto's media card everything moves into the part that shows.
- **Lists** on the truck screen (stops, weather, rest, fuel, info) all look alike and lie over the map, so nothing under them moves. While one is
  open, Close is the only button. Tap the title or drag to see the rest of a long one.
- **Gauge cluster**: a truck that shows Android Auto's next turn between the gauges also gets the next stop with its arrival
  time, and warnings (snow, closed roads), eight seconds at a time in place of the street name. Only while this app gives the
  directions and the next turn is over 10 km away. Settings on the phone turns it off.
- **Find food or a place** looks along the road ahead, by name or kind (fast food, restaurant, coffee), without needing a stop there first. Each
  place shows its town, distance, what it adds to the drive and when you'd be there. The button on the list goes from the whole route to around 30, 60,
  90 or 120 minutes from now and to the next stop. Favourites are one tap; the first four show in the truck. A name is looked for up to 600 km ahead, a kind up to 320 km.
- **Go past or go into a town**: adding a town on the phone asks which. Going past keeps the trip on the highway it already takes there, and
  the town still counts as a place to look for food around.
- **Search around a stop**: looks for a place by name around any stop or town, such as every A&W in a city, and puts the one that adds
  the least driving first. In the truck, earlier searches and common names can be tapped, since the keyboard only opens while parked.
- **Themes** for the truck screen: standard, LCARS, Vice, glass cockpit, Cyber and Aurora. Pick one under Settings on the phone, or with the
  menu in the truck. Caution and danger keep their own amber and red in every theme.
- The **menu button** on the truck screen holds what doesn't need its own button: adding a stop, fuel, everything ahead, the whole route, the info page and the settings (spoken directions, rest reminder, fuel warning, theme, light or dark).
- The **info page** shows the road you're on, position, speed, track, altitude above sea level, province or state, time zone and local time.
- **Arrival times** use the pace you've been holding against the limit, so pulling out of a stop doesn't upset them. Until there's a pace, the map's normal speeds count.
- **Time zones**: a time that isn't in the truck's own zone says which one it's in ("2:11 PM SK"), and while local and home time differ both show on the map.
  Settings has the home zone. The provinces that stopped changing their clocks in 2026 are written into the app (`core/Zones.kt`), so an old phone can't get them wrong.
- **Rests**: after the time set, the app asks how you're doing and lists the next places to stop. Choosing one starts the timer over, and so does a
  stop of five minutes. "I'm good" asks again after a while. Both times and an off switch are in Settings on the phone and in the truck. The cup button
  opens the same list at any time.
- The **arrival bar** shows the end of the day's drive or the next stop. Tap it to switch.
- **Reminders** for fuel, breaks and bad weather ahead pop up over whatever is on the car screen.

## Use

1. The phone opens on the list of trips. Tap **New trip**, then search for a place or press and hold on the map. Set when you
   leave and add meals, an overnight and other stops, then **Save trip**. Tap **Edit route** to work on the road:
   - **Other routes** shows up to four ways to drive it, or one part of it when there are stops, with the time each takes.
   - Drag the route onto the road you want. Zoomed out it goes to a main road, zoomed in to any road.
   - Move stops up or down, remove them, and change the start or destination. **Undo** goes back a step at a time.

   Weather, stations and road reports are looked up when you tap **Done**.
   Every trip is saved as you go. **All trips** goes back to the list, where **Edit** renames, copies, closes or deletes one.
   A saved trip keeps its road, stations, speed limits, start and times, so it opens without a signal. The weather and road
   reports are looked up fresh when there is one. Opened a kilometre or more from where its road starts, it gets a new road from there.

   You can also share a place from Google Maps and pick **Plan road trip**.
   Directions work too: share them from Google Maps and their stops and dragged points come along. The
   road between those points is worked out again here, so drag the route where you care which way it goes.
   Google doesn't document that link format.
   The trip always starts where the phone is. If the link started elsewhere, the app offers that start as a button.
   Tap a stop of yours to change what it's for or remove it. Tap a planned fuel or break stop to skip it, to
   be guided right up to it, or to swap a break for food nearby.
2. Check **Fuel** and **Leave**, and set the truck's numbers once under **Settings**.
3. In the truck, pick the trip from the list (**Trips** in the menu when another one is open), look over the summary and tap
   **Start**. Tapping the open trip in that list also shows the whole route and ends the drive. **Start drive** on the phone does the same. Prefer Google Maps' directions? Tap **Open in Google Maps** to send it the same stops;
   Road Trip's own directions go quiet so two voices don't talk over each other. Tap **Directions** to bring them back.
   **Share my ETA** opens the share sheet with your arrival time.
4. Tap **Filled up** in the fuel list on the car screen (or on the phone) after filling.

Parked for an hour and a half at an overnight stop, the drive pauses itself. Tap **Start drive** in the morning.

On the car screen, **Ahead** lists what's coming; tap a planned stop to skip it or be guided to it.
The search button adds a stop; the speaker button mutes the directions.

## How the numbers work

- Speed and fuel: Natural Resources Canada says 120 km/h burns about 20% more than 100 km/h. The app
  uses `(12000 + v²) / 22000`, which is constant rolling drag plus air drag that fits that figure.
- The pace meter compares against holding the posted limit, only on stretches posted 80 km/h or more.
  It also shows two arrival times, at the current speed and at the limit, with the planned stops in both. The current
  speed counts as staying that far over or under the limit for the rest of the day.
- Arrival times use normal road speeds plus the planned stops. There's **no live traffic**; Google Maps
  has that. Reported closures are shown, but the route isn't moved around them.
- Fuel level comes from the truck if Sync 3 shares it. Otherwise it's estimated from distance and speed,
  and corrected whenever Home Assistant passes on the truck's own reading (see below).
- For a trip more than 12 hours away the plan assumes a full tank at the start, whatever is in it today.
- A skipped break counts as taken, so the next one is timed from there.
- A stop of ten minutes counts as a break.

- Directions come from the same open map as the route. They have no lanes, and a recent road change may be missing; signs win.
- A new route after a wrong turn keeps the weather, stations and limits that still apply, so it only needs one request.
  It needs a signal. Without one the old route stays up and it tries again, a little less often each time.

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
Open-Meteo. Road reports: the provinces' 511 services as republished by Esri Canada, because their own
interfaces need a registered key. Esri's copy of Saskatchewan's stopped in December 2025, so that province needs
a free key from hotline.gov.sk.ca, pasted under **Settings**. It stays on the phone. Map tiles: OpenStreetMap, fetched only for what's on screen and kept 7 days, as their
[policy](https://operations.osmfoundation.org/policies/tiles/) requires.

## Build

The "Road Trip Build" workflow tests, builds, signs and publishes to the `trip-latest` release. First
install: **KingInstaller + Shizuku**, as with the other apps.

`LIVE=1 ./gradlew :trip:testDebugUnitTest --tests '*LiveTest*'` plans a real trip on the public servers.
