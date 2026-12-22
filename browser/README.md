# Truck Browser

A full-screen web browser for the phone and for the truck's screen, as an Android Auto 18.3+
**parked app** (same recipe as Aircraft Radar). Pages run in Android System WebView, which is
Chrome's engine, with the phone's own Widevine.

- Start page with Netflix, TSN, your bookmarks (hold one to remove it), and the real Netflix and TSN
  apps if they're on the phone. Android and Android Auto decide whether an app may open on the car
  screen.
- `⤢` hides the browser's own bar; swipe down from the top edge to bring it back. A site's own
  full-screen button fills the whole screen.
- `Desktop` asks for the desktop version of a site, remembered per site.
- Sign in **on the phone** first. The truck shares the same sign-ins. Saved passwords come from the
  phone's own autofill service. Chrome profile sync isn't possible: Google keeps it for its own browser.
- **Screen check** shows what the current screen reports about protected video and plays a free
  protected test clip.
- The driving cover hides the picture (not the sound) while aa-proxy reports the truck moving. It
  doesn't cover the real Netflix or TSN apps, because they aren't part of this app.

Protected video plays only through the normal, supported route. If a service refuses this browser or
the screen, the app doesn't work around it.

Builds: the "Truck Browser Build" workflow publishes `TruckBrowser.apk` to the
[`browser-latest`](https://github.com/jasonPenner83/aircraft-radar-parked/releases/tag/browser-latest) release, signed with `ci/debug.keystore`.
Install the first time with **KingInstaller + Shizuku**, then use **Update** on the start page.

`src/main/assets/check/shaka-player.js` is [Shaka Player](https://github.com/shaka-project/shaka-player)
5.3.10 (Apache-2.0), used only by Screen check. `CarKeyboard.kt` comes from the Nuvio fork.
