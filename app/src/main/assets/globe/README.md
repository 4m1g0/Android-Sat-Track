# Globe page

The 3D globe: CesiumJS and satellite.js, no Cesium ion, works without network. Run `tools/fetch_globe.sh` once to get `lib/` (not versioned).
Serve the `assets` folder over http(s) and open `globe/index.html`. Calls made before `ready` are queued.

| `window.globe` | Meaning |
|---|---|
| `setSatellites([{id, name, color, omm}])` | Replaces the set (15,000 at most). `color` is `#rrggbb`, `omm` a CelesTrak OMM JSON object. |
| `setClock(epochMs, rate)` | Simulated time runs from `epochMs` at `rate` (0 and negative too). |
| `setStations([{name, lat, lon, altM, active}])` | Ground stations. The first active one centres the view until the camera is moved. |
| `select(id \| null)` | Highlight, orbit, ground track, footprint, line to the ground and to the active station when above its horizon. |
| `setOptions({…})` | Only the given keys change. |
| · `imagery` | `offline` (default), `bluemarble`, `satellite`, `streets`, `dark`. |
| · `lighting` | Day and night (default `true`); with an online map, city lights at night. |
| · `labels` | `none`, `selected` (default), `all` (the first 500 satellites). |
| · `orbits`, `footprints` | `none`, `selected` (default), `all` (only with 60 satellites or fewer). Orbits show in 3D only. |
| · `tracks` | Future orbits of ground track (default 1, 20 at most). |
| · `mode` | `3D` (default), `2D`, `COLUMBUS`. |
| · `passArc` | `{fromMs, toMs}` or `null`: that stretch of the orbit and track of the selected satellite, highlighted. |
| `camera(kind)` | `free`, `home`, `station` (from above), `follow` (selected), `sky` (from the station, 3D; dragging leaves it). |
| `flyTo(id)` | Flies over the satellite. |
| `setPlacing({lat, lon} \| {} \| null)` | Choosing a place of the ground: a tap marks it and sends `place` instead of picking a satellite. With coordinates, that place starts marked. Meanwhile there is no night. `null` ends. |
| `setVisible(bool)` | `false` stops rendering. |
| `stats()` | `{fps, satellites, webgl, tilesError}` |
| `inspect(id)` | For tests: clock, selection, camera and where that satellite is (Earth fixed metres and screen pixels). |

Messages to the host, `window.host.postMessage(json)` when `window.host` exists:

| `type` | Fields | When |
|---|---|---|
| `ready` | | The globe is on screen. |
| `pick` | `id` or `null` | Tap on a satellite (nearest within 24 px) or on nothing. The page has already selected it. |
| `place` | `lat`, `lon` | Tap on the ground while a place is being chosen. |
| `camera` | `kind` | The page left the asked camera: a drag in `sky`, zooming far out of `follow`, nothing to follow. |
| `error` | `message` | |

Test: `node tools/test_globe/test.mjs [screenshot folder]` (Node 22, google-chrome). `GLOBE_GPU=1` for real frame rates, `GLOBE_ONLINE=1` to try
the online maps.
