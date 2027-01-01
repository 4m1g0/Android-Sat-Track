# Lizard Sat

Satellite tracker for Android with a 3D globe, in the spirit of Gpredict, for people who listen to and operate satellites. Kotlin and Compose; the globe is CesiumJS in a WebView. English and
Spanish. Sister of [Lizard Sat](https://github.com/4m1g0/Lizard-Sat), the version for the computer.

![A pass of the ISS over Madrid: on the globe, and its page with the polar plot](docs/img/iss-pass.png)

| Screen | What it has |
|---|---|
| Globe | 3D, 2D and 2.5D; orbits, ground tracks, footprints, day and night; cameras (free, follow, from the station, sky); offline map or imagery of NASA, Esri, OpenStreetMap and CARTO; any time at any speed, also backwards |
| Passes | List and timeline by days, past and future; filters; overlaps; page of each pass with polar plot, elevation, Doppler, table, share, calendar and CSV |
| Sky | What is over the horizon now; compass; pointing help for a hand held antenna |
| Satellites | Search, favourites, groups; live data, orbit, elements, frequencies of SatNOGS and your own; links to SatNOGS, CelesTrak and TinyGS; add by TLE, OMM, elements, planned orbit or number |
| Sources | CelesTrak by default; any address with TLE or OMM, updated alone; files. When each one was updated and how old its elements are |
| Rotator and radio | `rotctld` and `rigctld` (Hamlib) by the network, with Doppler |

Notifications before the passes of the favourites. To follow only one constellation: Sources > Add source > address or file > "Follow only this one".

Prefer OMM (JSON) to TLE: catalogue numbers over 99999 do not fit in a TLE, and CelesTrak leaves those satellites out of its TLE files (for example FOSSASAT-2E27, 101140).

## Status

Tested on the PC: SGP4/SDP4 against Vallado's verification set (error under 1e-5 km), passes against skyfield (503 passes, none missing, AOS and LOS within 0.2 s), parsers with real files.
Tested in an emulator (Android 16): the screens, 16,976 satellites at the same time, notifications, rotator and radio against an imitation of Hamlib.
Tested on a Xiaomi 13T Pro (`PhoneTest`): the screens, the globe at 60 frames per second, the GPS, and the compass and the pointing help with the phone lying flat (within 5° of the orientation of the system).
**Not tested**: a real rotator or radio, and pointing at the sky with the phone raised.

## Build

Needs JDK 21 and the Android SDK with `platforms;android-37.2` and `build-tools;37.0.0`.

```bash
tools/fetch_globe.sh                      # once: CesiumJS and satellite.js, with their checksums
export JAVA_HOME=~/Android/jdk            # local.properties: sdk.dir=<path of the SDK>
./gradlew :app:assembleRelease            # app/build/outputs/apk/release/app-release.apk, signed with the key of the public versions, or with the debug key if there is none
./gradlew :core:test :app:testDebugUnitTest
node tools/test_globe/test.mjs            # the globe in Chrome; see its header
```

`core/` is plain Kotlin without Android (orbits, parsers, passes, Hamlib). `app/src/main/assets/globe/` is the page of the globe, shared with the web version of Lizard Sat; its API is in the README there.

GPL-3.0-or-later. CesiumJS (Apache-2.0), satellite.js (MIT), SGP4 after Vallado and Brandon Rhodes (MIT). Data: CelesTrak, SatNOGS DB (CC BY-SA 4.0), names of the satellites of TinyGS.
