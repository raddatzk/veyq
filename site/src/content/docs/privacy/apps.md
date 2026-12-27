---
title: "Privacy in the veyq apps"
description: The privacy policy of the veyq apps — who is responsible, what the app connects to, what stays on your device, and your rights.
sources:
  - docs/crosscutting/native-apps.md
  - docs/decisions/0143-the-apps-draw-a-memorys-places-and-maps-mapkit-on-apple-the-cores-raster-map-elsewhere-one-consent-per-device.md
  - docs/decisions/0164-the-phone-and-mac-apps-ship-as-a-signed-apk-and-dmg-on-the-release-and-through-the-stores-where-a-platform-has-no-other-way.md
---

Last updated: 27 December 2026

This policy covers the veyq apps on iPhone, iPad, Mac, Apple TV, Android, Linux and Windows.

**In short:** the app talks to the veyq server you choose. I, who provide the app, receive none of it. There are no
ads, no tracking and no usage statistics in the app.

## Who is responsible

**For the app:**

Kevin Raddatz  
Email: veyq@raddatz.me

**For your server,** whoever runs it is responsible. That is usually someone else: your family, your club or you
yourself. Your account and everything you keep in veyq is there, not with me. What that server processes, why and for
how long is in its own privacy notice, which you find on your server at `/privacy`.

## What the app sends to your server

The app transmits what you do: it signs you in, uploads things and fetches them. It encrypts photos, files, names and
notes on your device first, and the server cannot read them ([Is my data safe?](/privacy/is-my-data-safe/)). The
server can read what it needs to run, such as your email address, the size of a file and the time it was uploaded. As
with any connection, it also sees your IP address.

Encrypted content may be kept in storage outside the server. The app then loads it directly from there, and that
provider sees your IP address. Your server's privacy notice says who it is.

When you open a link someone sent you, the app connects to the server the link comes from.

## Which other services the app asks

Some features need a service outside your server. Whoever runs your server decides which one, and can switch it off.
Each of these services sees your IP address and, except for Apple Maps, usually also learns your server's address with
the request.

- **Maps.** Only once you turn on map services. On iPhone, iPad and Mac the map comes from Apple (Apple Maps),
  elsewhere from the map service your server uses. The service sees which area you look at. You can turn maps off
  again at any time.
- **Place names.** Also only with map services on. The service receives the coordinates of the place whose name is
  looked up.
- **Check for leaked passwords.** When you choose a new password. The service receives the first five characters of
  its SHA-1 hash, not the password.
- **Exchange rates.** When an entry in a Pot is in another currency, at most once a day. The request names only the
  date.

The legal basis for maps and place names is your consent (Art. 6(1)(a) GDPR), for the other two the legitimate
interest in protecting your account and saving you from looking rates up (Art. 6(1)(f) GDPR).

## What stays on your device

- **Your sign-in.** If you stay signed in, the keys for it are in your device's protected storage, on Apple devices
  the Keychain. Your device itself checks Face ID, Touch ID or your fingerprint. The app only learns whether it
  worked.
- **Things for on the go.** The app keeps what you view or make available offline, encrypted. You set how much space
  it may use ([Use content offline](/getting-started/use-content-offline/)).
- **Settings,** such as language, appearance and your consent to maps.
- **Files you send through the share sheet.** On iPhone and iPad they are in the app's storage unencrypted until they
  are uploaded. The app then deletes them.

When you sign out, the app deletes your sign-in and the things for on the go from this device.

## Which permissions the app needs

- **Camera:** to read QR codes, for example on your Emergency Kit or from another device. The picture stays on the
  device.
- **Photos:** on Apple devices only to save a picture to your photos. On Android also to upload photos and videos with
  the place they were taken, if you allow it.
- **Local network:** to reach a server in your home.
- **Notifications (Android):** to show the progress of uploads and downloads and the music controls.

The app also works if you decline any of these, only the feature in question does not.

## App Store, Google Play and test versions

If you get the app from a store, its provider processes your data under its own responsibility:
[Apple](https://www.apple.com/legal/privacy/) or [Google](https://policies.google.com/privacy). If you allowed your
device to share crash reports with app providers, I receive those reports. They contain technical details such as the
device model, the system version and the place in the program, but not your name. I use them only to
fix errors. On Apple devices you withdraw that consent under **Settings → Privacy & Security → Analytics &
Improvements**.

If you test the app through TestFlight, I also receive your name and email address if I invited you with them, how
often you start the app, and the feedback you send.

The legal basis is the legitimate interest in an app that works (Art. 6(1)(f) GDPR), and for testing your consent
(Art. 6(1)(a) GDPR). What I keep of it
myself I delete once the error is fixed, after 90 days at the latest.

## If you write to me

I then process your message and your address to answer you (Art. 6(1)(f) GDPR). I delete both once the matter is settled, after a year at the latest.

## Deleting your account

You can do that in the app under Settings. It is deleted on your server. What stays there afterwards, and for how
long, is in that server's privacy notice.

## Your rights

You can ask what is stored about you, and have it corrected, deleted, restricted or handed to you (Art. 15 to 20
GDPR). You can withdraw a consent for the future at any time. For your account or your content, turn to whoever runs
your server, because I have no access to it. For the app, write to me.

**Objection:** where this policy relies on a legitimate interest (Art. 6(1)(f) GDPR), you can object at any time on
grounds relating to your particular situation (Art. 21 GDPR).

You can also complain to a data protection authority, for example the one where you live.

## Changes

If the app changes, I update this page. The date at the top says when it is from.
