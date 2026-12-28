# Ferrostar Trip (test build)

Road Trip with [Ferrostar](https://github.com/stadiamaps/ferrostar) (BSD-3-Clause) giving the directions, to
see whether it does better than Road Trip's own. It installs beside Road Trip (`com.jason.roadtrip.ferrostar`),
publishes to its own release (`trip-ferrostar-latest`) and can't change Road Trip or its updates.

## What Ferrostar does here

- Follows the route: where the truck is, which step it's on, when it has left the route.
- Times the spoken directions, in the route service's own words.
- Shows the lanes at a turn when the map has them.

The map, weather, stops, road reports, fuel, pace meter and planner are Road Trip's, unchanged. Ferrostar has its
own map screens too, but they'd replace all of that.

The phone's **Directions** button switches between Ferrostar and Road Trip's own directions, also during a drive.
Trips it can't follow (the backup route service answered, or Ferrostar failed) get Road Trip's own, and the button says so.

## Following Google Maps

**Directions, Follow Google Maps** makes Google Maps the navigator. This app then gives no directions and never tells
Android Auto that it's navigating, so Maps keeps going. It reads the notification Maps shows during a drive (`Gmaps.kt`),
after the driver allows notification access, and uses it for:

- the next turn on the car screen, in Maps' own words and with Maps' own arrow;
- arrival, stop and weather times, scaled to Maps' time for the road, traffic included;
- the route line. The notification has the distance left but not the route. When that disagrees with this app's route for
  90 seconds, it looks for another way of that length, and says so on the map when it can't find one.

The notification isn't a documented format and has changed before. **Directions, What Google Maps is sharing** shows the
exact text and what was understood. The tests use made-up notifications in the forms other projects have reported; a real
one hasn't been seen yet, nor whether Maps keeps it up while Android Auto is connected.

## How it's built

`prepare.sh` copies `trip/src` to `build/shared` and applies `changes.patch`; `src/` holds what's new, mostly
`Ferro.kt`. If `trip/` changes and the patch no longer fits, `prepare.sh` stops: fix the copy and make the patch again with
`makepatch.sh`.

    ./prepare.sh
    ../gradlew -p . assembleRelease

The tests run Ferrostar on this computer, and the published library is for Android only. Build the
[crate](https://crates.io/crates/ferrostar) of the same version with `cargo build --release` and point `FERROSTAR_LIB` at
its `target/release`.

Routes come from the same server as Road Trip's (FOSSGIS Valhalla), asked for in the format Ferrostar reads. That answer
also carries the speed limits.

## Comparison

`FerroTest` drives saved real routes (across Winnipeg, and every turn between Winnipeg and Edmonton) through both, with GPS
error of 0, 5 and 12 m:

| | Ferrostar | Road Trip's own |
|---|---|---|
| Turns announced | all | all |
| Reroutes that weren't needed | 0 | 0 |
| Noticing a wrong turn at 50 km/h | 6 s | 12 s |
| Last words before a highway exit | 240-300 m | 165-210 m |

Most of the wrong-turn gain is settings (50 m and 2 fixes here; 60 m and 7 s in Road Trip), so Road Trip could be made
quicker without Ferrostar.
