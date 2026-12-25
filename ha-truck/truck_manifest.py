#!/usr/bin/env python3
"""Turns the manifest of the Home Assistant app into that of a parked app.

Usage: truck_manifest.py <app/src/main/AndroidManifest.xml>

Android Auto lists a sideloaded app on the car screen when its launcher activity has CAR_LAUNCHER and the
application is in the video category. All other intent filters go, so that this second install doesn't compete with
the normal Home Assistant app for links, NFC tags, sharing, widgets, tiles or the assistant. The components stay,
because the app's own code refers to them.
"""
import re
import sys

LABEL = "HA Truck"
PARKED_FILTER = """<intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
                <category android:name="android.intent.category.CAR_LAUNCHER" />
            </intent-filter>"""
FILTER = re.compile(r"\s*<intent-filter\b.*?</intent-filter>", re.S)
HEALTH = re.compile(r'\s*<uses-permission android:name="android\.permission\.health\.[^>]*/>')


def replace_once(text, old, new):
    if text.count(old) != 1:
        sys.exit(f"Expected one match, found {text.count(old)}: {old}")
    return text.replace(old, new)


def main(path):
    with open(path, encoding="utf-8") as file:
        text = file.read()
    text = HEALTH.sub("", FILTER.sub("", text))
    text = replace_once(
        text,
        'android:label="@string/app_name"',
        f'android:label="{LABEL}"\n        android:appCategory="video"',
    )
    activity = re.search(
        r'<activity\s+android:name="io\.homeassistant\.companion\.android\.launch\.LaunchActivity".*?>', text, re.S
    )
    if not activity:
        sys.exit("LaunchActivity not found")
    opening = replace_once(activity.group(), "|uiMode", "|uiMode|density")
    text = text[: activity.start()] + opening + "\n            " + PARKED_FILTER + text[activity.end():]
    with open(path, "w", encoding="utf-8") as file:
        file.write(text)


if __name__ == "__main__":
    main(sys.argv[1])
