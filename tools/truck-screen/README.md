# Truck screen on a PC

Runs Android Auto from the phone in a Windows window sized like the truck's Sync 3 screen, using
Google's [Desktop Head Unit](https://developer.android.com/training/cars/testing/dhu). Nothing is
installed on the phone: it shows the apps already there.

**Once, on the phone**
1. Turn on Developer options and USB debugging.
2. Android Auto settings: tap Version, then tap Version and permission info ten times, and allow
   development settings.

**Each time**
1. Android Auto settings > three-dot menu > Start head unit server.
2. Connect the phone by USB and run `truck-screen.cmd`. For Wi-Fi, run `truck-screen.cmd -Pair` once.

If the window stays black, close it, stop and start the head unit server, and run it again.

`fuel 28` in the console sets the fuel level Android Auto reports. Road Trip treats that as the
truck's real level, so set it back before a drive. `location` does not move Road Trip, which reads
the phone's own position.
