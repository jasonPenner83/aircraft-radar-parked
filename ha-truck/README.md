# HA Truck

The official [Home Assistant app](https://github.com/home-assistant/android) (Apache-2.0) as an Android Auto parked
app. It installs next to the normal app (`io.homeassistant.companion.android.truck`) and has its own sign-in.

There is no copy of the app here. The "HA Truck Build" workflow gets the release in `UPSTREAM_VERSION`, applies
`truck.patch` and `truck_manifest.py`, and builds the `minimal` flavor, which has no Android Auto car app of its own.
Android Auto lists a sideloaded parked app only if it has `CAR_LAUNCHER` and `appCategory="video"`, does not declare a
car app, and was installed with the Play Store as installer (KingInstaller + Shizuku).

What is different from the normal app (`TruckMode.kt` in the patch has the settings):

- It opens the dashboard at `/car-home`. If the server has no such dashboard, it opens the default one.
- On the car screen it is full screen, and the page is always 800 CSS pixels wide, whatever density Android Auto picks.
- It reports no sensors and shows no notifications, because the normal app does.
- It doesn't offer itself for links, NFC tags, sharing, widgets, tiles or the assistant.

To update to a newer release, change `UPSTREAM_VERSION`. If the patch no longer applies, clone that release, fix the
changes there and save them with `git add -A && git diff --cached > truck.patch`, before running `truck_manifest.py`.

The workflow tests each build on an emulator: it signs in to a real Home Assistant, opens the app on an 800x480
second screen at three densities, and checks the size that the dashboard gets.
