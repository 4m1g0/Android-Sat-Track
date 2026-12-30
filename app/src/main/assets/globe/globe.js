'use strict';
// The 3D globe. The host (Android WebView or a web application) drives it through window.globe and listens on window.host. See README.md.
(() => {
    const MU = 398600.4418;                     // km3/s2
    const RE = 6378.137;                        // km
    const MAX_SATELLITES = 15000;
    const EXACT_LIMIT = 200;                    // up to this many satellites, all are propagated every frame
    const ALL_LIMIT = 60;                       // most orbits or footprints drawn at once
    const MAX_LABELS = 500;
    const PICK_RADIUS = 24;                     // CSS px
    const GROUND_M = 8000;                      // lines "on the ground" float this high, so the globe does not cut them

    const GIBS = 'https://gibs.earthdata.nasa.gov/wmts/epsg3857/best/';
    const IMAGERY = {
        offline: { credit: 'Natural Earth II' },
        bluemarble: {
            url: GIBS + 'BlueMarble_ShadedRelief_Bathymetry/default/GoogleMapsCompatible_Level8/{z}/{y}/{x}.jpeg', maximumLevel: 8,
            credit: 'Imagery: NASA EOSDIS GIBS',
        },
        satellite: {
            url: 'https://services.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}', maximumLevel: 18,
            credit: 'Tiles © Esri — Source: Esri, Maxar, Earthstar Geographics, and the GIS User Community',
        },
        streets: { url: 'https://tile.openstreetmap.org/{z}/{x}/{y}.png', maximumLevel: 19, credit: '© OpenStreetMap contributors' },
        dark: {
            url: 'https://{s}.basemaps.cartocdn.com/dark_all/{z}/{x}/{y}.png', maximumLevel: 18, subdomains: 'abcd',
            credit: '© OpenStreetMap contributors © CARTO',
        },
    };
    const NIGHT = { url: GIBS + 'VIIRS_Black_Marble/default/2016-01-01/GoogleMapsCompatible_Level8/{z}/{y}/{x}.png', maximumLevel: 8 };

    const post = (message) => window.host?.postMessage(JSON.stringify(message));
    const reportError = (e) => post({ type: 'error', message: String(e?.message ?? e) });
    window.addEventListener('error', (e) => reportError(e.message));
    window.addEventListener('unhandledrejection', (e) => reportError(e.reason));

    const options = { imagery: 'offline', lighting: true, labels: 'selected', orbits: 'selected', tracks: 1, footprints: 'selected', mode: '3D',
        passArc: null };
    let satjs, C, viewer, scene, camera;
    let ready = false, webgl = false, tilesError = 0;
    let visible = true, frameRequest = 0, frameAt = 0, frameMs = 0, frames = 0, fps = 0, fpsSince = 0;
    let clockEpoch = Date.now(), clockRate = 1, clockT0 = performance.now();
    let sats = [], byId = new Map(), selectedId = null, stations = [], cameraKind = 'free';
    let points, labels, stationPoints, stationLabels, skyLines, skyLabels, orbitLines, lines;
    let stale = true, lastSim = 0, cursor = 0, overlaysDirty = true, orbitAt = 0, trackAt = 0, orbitReal = 0, trackReal = 0;
    let unplaced = true;                        // until somebody chooses a view, the first active station is brought to the centre
    let followPoint = null;                     // last projected subpoint of the followed satellite in 2D and Columbus view
    let onlineLayers = [];
    let placing = false, placePoint, placed = null;    // choosing a place of the ground: the taps give coordinates and not satellites
    const queue = [];

    // ---- time and orbits ----

    const simNow = () => clockEpoch + (performance.now() - clockT0) * clockRate;
    const julian = (ms) => ms / 86400000 + 2440587.5;
    const gmstAt = (ms) => satjs.gstime(julian(ms));
    const sgp4At = (sat, ms) => satjs.sgp4(sat.satrec, (julian(ms) - sat.satrec.jdsatepoch) * 1440);
    const periodMs = (sat) => 2 * Math.PI / sat.satrec.no * 60000;
    const selected = () => byId.get(selectedId);

    /** TEME km to Earth fixed metres. */
    function fixed(x, y, z, gmst, result = new C.Cartesian3()) {
        const c = Math.cos(gmst), s = Math.sin(gmst);
        result.x = (x * c + y * s) * 1000;
        result.y = (y * c - x * s) * 1000;
        result.z = z * 1000;
        return result;
    }

    function compute(sat, ms) {
        const state = sgp4At(sat, ms);
        sat.alive = !!state && Number.isFinite(state.position.x);
        if (sat.alive) { sat.r = state.position; sat.v = state.velocity; }
        sat.t = ms;
    }

    /** Position at [ms] from the last propagation: velocity plus gravity, so that it holds for a minute or more. */
    function extrapolate(sat, ms, gmst, result) {
        const dt = (ms - sat.t) / 1000, r = sat.r, v = sat.v;
        const r2 = r.x * r.x + r.y * r.y + r.z * r.z, g = -0.5 * MU / (r2 * Math.sqrt(r2)) * dt * dt;
        return fixed(r.x + v.x * dt + g * r.x, r.y + v.y * dt + g * r.y, r.z + v.z * dt + g * r.z, gmst, result);
    }

    const scratch = {};
    function updateSatellites(sim, gmst) {
        const n = sats.length;
        if (!n) return;
        if (stale || n <= EXACT_LIMIT) {
            for (const sat of sats) compute(sat, sim);
        } else {
            // Round robin, faster when simulated time runs faster, within a time budget so that frames are not lost.
            const wanted = Math.min(n, Math.max(Math.ceil(n / 60), Math.ceil(n * Math.abs(sim - lastSim) / 30000)));
            // A quarter of the frame at most: on a slow device a fixed budget would leave the positions far behind.
            const until = performance.now() + Math.max(8, frameMs / 4);
            for (let i = 0; i < wanted && (i % 256 || performance.now() < until); i++) {
                compute(sats[cursor = (cursor + 1) % n], sim);
            }
            const sel = selected();
            if (sel) compute(sel, sim);
        }
        // With many satellites, a point is only rewritten when it would move half a pixel.
        const height = Math.max(camera.positionCartographic?.height ?? 1e7, 2e5) / 1000;
        const threshold = n <= EXACT_LIMIT ? 0 : 0.5 * height / Math.max(scene.canvas.clientHeight, 1) / 7.5 * 1000;
        const occluder = options.mode === '3D' ? new C.EllipsoidalOccluder(C.Ellipsoid.WGS84, camera.positionWC) : null;
        for (const sat of sats) {
            const isSelected = sat.id === selectedId;
            if (stale || isSelected || Math.abs(sim - sat.shownAt) >= threshold) {
                sat.shownAt = sim;
                if (sat.alive) {
                    const position = extrapolate(sat, sim, gmst, scratch);
                    sat.point.position = position;
                    if (sat.label) sat.label.position = position;
                }
            }
            // Labels and the selected point are drawn over everything, so that the globe does not cut them: hide them behind it here.
            const front = sat.alive && (!(sat.label || isSelected) || !occluder || occluder.isPointVisible(sat.point.position));
            const show = isSelected ? front : sat.alive;
            if (sat.point.show !== show) sat.point.show = show;
            if (sat.label && sat.label.show !== front) sat.label.show = front;
        }
        stale = false;
    }

    // ---- satellites ----

    const color = (css) => C.Color.fromCssColorString(String(css)) ?? C.Color.WHITE.clone();

    function setSatellites(list) {
        const old = byId;
        byId = new Map();
        sats = [];
        for (const item of list.slice(0, MAX_SATELLITES)) {
            const key = JSON.stringify(item.omm);
            let satrec = old.get(item.id)?.key === key ? old.get(item.id).satrec : null;
            try {
                satrec ??= satjs.json2satrec(item.omm);
            } catch (e) {
                reportError(`bad elements for ${item.name}: ${e.message}`);
                continue;
            }
            if (byId.has(item.id)) continue;
            const sat = { id: item.id, name: String(item.name ?? item.id).slice(0, 40), css: item.color, color: color(item.color), key, satrec,
                alive: false, t: 0, shownAt: 0 };
            byId.set(sat.id, sat);
            sats.push(sat);
        }
        points.removeAll();
        const size = sats.length > 2000 ? 3 : sats.length > EXACT_LIMIT ? 4 : 7;
        for (const sat of sats) {
            sat.baseSize = size;
            sat.point = points.add({ id: sat.id, pixelSize: size, color: sat.color, show: false });
        }
        cursor = 0;
        stale = true;
        refreshMarks();
    }

    /** Selection highlight and labels. */
    function refreshMarks() {
        labels.removeAll();
        for (const sat of sats) {
            const isSelected = sat.id === selectedId;
            sat.point.pixelSize = isSelected ? 13 : sat.baseSize;
            sat.point.outlineWidth = isSelected ? 2 : 0;
            sat.point.outlineColor = C.Color.WHITE;
            sat.point.disableDepthTestDistance = isSelected ? Number.POSITIVE_INFINITY : 0;
            sat.label = null;
            if (options.labels === 'none' || !(isSelected || options.labels === 'all' && labels.length < MAX_LABELS)) continue;
            sat.label = labels.add({
                id: sat.id, text: sat.name, font: `${isSelected ? 'bold 14' : '12'}px sans-serif`, fillColor: C.Color.WHITE,
                outlineColor: C.Color.BLACK, outlineWidth: 3, style: C.LabelStyle.FILL_AND_OUTLINE, pixelOffset: new C.Cartesian2(10, -10),
                disableDepthTestDistance: Number.POSITIVE_INFINITY, position: sat.point.position, show: false,
            });
        }
        stale = true;
        overlaysDirty = true;
    }

    // ---- stations ----

    const activeStation = () => stations.find((s) => s.active);

    function setStations(list) {
        stations = list.map((s) => ({ ...s, position: C.Cartesian3.fromDegrees(s.lon, s.lat, (s.altM ?? 0) + 100) }));
        stationPoints.removeAll();
        stationLabels.removeAll();
        for (const s of stations) {
            const tint = s.active ? color('#ff5252') : color('#b0bec5');
            s.point = stationPoints.add({ position: s.position, pixelSize: s.active ? 9 : 6, color: tint, outlineColor: C.Color.WHITE,
                outlineWidth: 1.5, disableDepthTestDistance: Number.POSITIVE_INFINITY });
            s.label = stationLabels.add({ position: s.position, text: String(s.name ?? '').slice(0, 40), font: '12px sans-serif',
                fillColor: C.Color.WHITE, outlineColor: C.Color.BLACK, outlineWidth: 3, style: C.LabelStyle.FILL_AND_OUTLINE,
                pixelOffset: new C.Cartesian2(8, 10), disableDepthTestDistance: Number.POSITIVE_INFINITY });
        }
        if (cameraKind === 'station' || cameraKind === 'sky') setCamera(cameraKind);
        else if (unplaced && activeStation()) {
            goHome();
            unplaced = false;
        }
    }

    function updateStations() {
        const occluder = options.mode === '3D' ? new C.EllipsoidalOccluder(C.Ellipsoid.WGS84, camera.positionWC) : null;
        for (const s of stations) {
            // The occluder is strict at the surface: test a point well above it.
            const show = cameraKind !== 'sky'
                && (!occluder || occluder.isPointVisible(C.Cartesian3.multiplyByScalar(s.position, 1.001, scratch)));
            s.point.show = show;
            s.label.show = show;
        }
        placePoint.show = !!placed && (!occluder || occluder.isPointVisible(C.Cartesian3.multiplyByScalar(placed, 1.001, scratch)));
    }

    // ---- orbit, ground track, footprint and lines ----

    const material = (tint, alpha, dashed) =>
        C.Material.fromType(dashed ? 'PolylineDash' : 'Color', { color: tint.withAlpha(alpha) });

    const addLine = (collection, positions, width, tint, alpha = 1, dashed = false) =>
        collection.add({ positions, width, material: material(tint, alpha, dashed) });

    /** TEME samples in metres, not rotated: the collection that draws them turns them with the Earth. */
    function inertialArc(sat, fromMs, toMs, steps) {
        const positions = [];
        for (let i = 0; i <= steps; i++) {
            const state = sgp4At(sat, fromMs + (toMs - fromMs) * i / steps);
            if (state) positions.push(new C.Cartesian3(state.position.x * 1000, state.position.y * 1000, state.position.z * 1000));
        }
        return positions;
    }

    function subpoint(position) {
        const carto = C.Cartographic.fromCartesian(position);
        return carto && { lat: carto.latitude, lon: carto.longitude, height: carto.height };
    }

    function groundArc(sat, fromMs, toMs, steps) {
        const positions = [];
        for (let i = 0; i <= steps; i++) {
            const ms = fromMs + (toMs - fromMs) * i / steps, state = sgp4At(sat, ms);
            if (!state) continue;
            const p = subpoint(fixed(state.position.x, state.position.y, state.position.z, gmstAt(ms)));
            if (p) positions.push(C.Cartesian3.fromRadians(p.lon, p.lat, GROUND_M));
        }
        return positions;
    }

    /** Circle of the ground from where the satellite is above the horizon. */
    function footprint(position) {
        const p = subpoint(position);
        if (!p || p.height <= 0) return [];
        const d = Math.acos(RE / (RE + p.height / 1000)), positions = [];
        for (let i = 0; i <= 120; i++) {
            const bearing = i * Math.PI / 60;
            const lat = Math.asin(Math.sin(p.lat) * Math.cos(d) + Math.cos(p.lat) * Math.sin(d) * Math.cos(bearing));
            const lon = p.lon + Math.atan2(Math.sin(bearing) * Math.sin(d) * Math.cos(p.lat),
                Math.cos(d) - Math.sin(p.lat) * Math.sin(lat));
            positions.push(C.Cartesian3.fromRadians(lon, lat, GROUND_M));
        }
        return positions;
    }

    let trackList = [], footprintList = [], nadirLine, sightLine;

    /** The satellites whose orbit or footprint is shown. */
    function chosen(option) {
        if (option === 'none') return [];
        if (option === 'all' && sats.length <= ALL_LIMIT) return sats;
        return selected() ? [selected()] : [];
    }

    function rebuildOrbits(sim) {
        orbitLines.removeAll();
        for (const sat of chosen(options.orbits)) {
            const isSelected = sat.id === selectedId, half = periodMs(sat) / 2;
            addLine(orbitLines, inertialArc(sat, sim - half, sim + half, isSelected ? 360 : 90),
                isSelected ? 2 : 1, sat.color, isSelected ? 0.95 : 0.35);
        }
        const sel = selected(), arc = options.passArc;
        if (sel && arc) addLine(orbitLines, inertialArc(sel, arc.fromMs, arc.toMs, 90), 6, color('#ffb300'));
        orbitAt = sim;
    }

    function rebuildTracks(sim) {
        for (const line of trackList) lines.remove(line);
        trackList = [];
        const sat = selected(), tracks = Math.max(0, Math.min(options.tracks, 20));
        if (sat) {
            const period = periodMs(sat);
            trackList.push(addLine(lines, groundArc(sat, sim - period / 2, sim, 90), 1.5, sat.color, 0.35));
            if (tracks > 0) trackList.push(addLine(lines, groundArc(sat, sim, sim + period * tracks, Math.ceil(150 * tracks)), 2, sat.color,
                0.85, true));
            const arc = options.passArc;
            if (arc) trackList.push(addLine(lines, groundArc(sat, arc.fromMs, arc.toMs, 90), 5, color('#ffb300')));
        }
        trackAt = sim;
    }

    function updateOverlays(sim, gmst) {
        const real = performance.now(), sel = selected();
        // Rebuilt when simulated time has moved enough, at most four times a second.
        const outdated = (builtAt, builtReal, limit) => overlaysDirty || Math.abs(sim - builtAt) > limit && real - builtReal > 250;
        if (outdated(orbitAt, orbitReal, 60000)) { rebuildOrbits(sim); orbitReal = real; }
        if (outdated(trackAt, trackReal, sel ? periodMs(sel) / 400 : Infinity)) { rebuildTracks(sim); trackReal = real; }
        overlaysDirty = false;
        orbitLines.modelMatrix = C.Matrix4.fromRotationTranslation(C.Matrix3.fromRotationZ(-gmst));
        orbitLines.show = options.mode === '3D';
        // From the ground, lines that lie on it would float above the horizon.
        lines.show = cameraKind !== 'sky';

        const wanted = chosen(options.footprints).filter((s) => s.alive);
        while (footprintList.length > wanted.length) lines.remove(footprintList.pop());
        while (footprintList.length < wanted.length) footprintList.push(addLine(lines, [], 1.5, C.Color.WHITE));
        wanted.forEach((sat, i) => {
            const line = footprintList[i], style = `${sat.css}${sat.id === selectedId}`;
            line.positions = footprint(extrapolate(sat, sim, gmst));
            if (line.style !== style) {
                line.style = style;
                line.material = material(sat.color, sat.id === selectedId ? 0.8 : 0.35);
            }
        });

        const position = sel?.alive ? sel.point.position : null;
        const below = position && subpoint(position);
        nadirLine.show = !!below && options.mode !== '2D';
        if (nadirLine.show) nadirLine.positions = [C.Cartesian3.fromRadians(below.lon, below.lat, 0), position];
        const station = activeStation();
        sightLine.show = false;
        if (position && station && cameraKind !== 'sky') {
            const towards = C.Cartesian3.subtract(position, station.position, scratch);
            const up = C.Ellipsoid.WGS84.geodeticSurfaceNormal(station.position);
            if (C.Cartesian3.dot(towards, up) > 0) {
                sightLine.show = true;
                sightLine.positions = [station.position, position];
            }
        }
    }

    // ---- camera ----

    function release() {
        camera.lookAtTransform(C.Matrix4.IDENTITY);
        camera.frustum.fov !== undefined && (camera.frustum.fov = C.Math.toRadians(60));
        scene.screenSpaceCameraController.enableInputs = true;
        skyLines.show = skyLabels.show = false;
        followPoint = null;
    }

    function breakFollow() {
        release();
        cameraKind = 'free';
        post({ type: 'camera', kind: 'free' });
    }

    /** Distance from the centre of the Earth at which it fits the screen. */
    function fitDistance() {
        const aspect = scene.canvas.clientWidth / Math.max(scene.canvas.clientHeight, 1), half = C.Math.toRadians(30);
        const narrow = aspect < 1 ? Math.atan(Math.tan(half) * aspect) : Math.atan(Math.tan(half) / aspect);
        return RE * 1000 * 1.08 / Math.sin(narrow);
    }

    function lookDown(lon, lat, height, duration) {
        const view = { destination: C.Cartesian3.fromDegrees(lon, lat, height), orientation: { heading: 0, pitch: -C.Math.PI_OVER_TWO, roll: 0 } };
        if (duration) camera.flyTo({ ...view, duration });
        else camera.setView(view);
    }

    function goHome() {
        const s = activeStation();
        lookDown(s?.lon ?? 0, s?.lat ?? 20, fitDistance() - RE * 1000, 0);
    }

    function project(position) {
        const p = subpoint(position);
        return scene.mapProjection.project(new C.Cartographic(p.lon, p.lat, 0));
    }

    function setCamera(kind) {
        unplaced = false;
        camera.cancelFlight();
        release();
        cameraKind = 'free';
        const sat = selected(), station = activeStation();
        if (kind === 'home') {
            goHome();
        } else if (kind === 'station' && station) {
            lookDown(station.lon, station.lat, 2500000, 0);
            cameraKind = 'station';
        } else if (kind === 'follow' && sat?.alive) {
            cameraKind = 'follow';
            const sim = simNow();
            compute(sat, sim);
            const position = extrapolate(sat, sim, gmstAt(sim));
            if (options.mode === '3D') {
                camera.lookAtTransform(C.Transforms.eastNorthUpToFixedFrame(position),
                    new C.HeadingPitchRange(0, C.Math.toRadians(-55), 4000000));
            } else {
                const p = subpoint(position);
                lookDown(C.Math.toDegrees(p.lon), C.Math.toDegrees(p.lat), 8000000, 0);
                followPoint = project(position);
            }
        } else if (kind === 'sky' && station && sat) {
            if (options.mode !== '3D') setMode('3D');
            cameraKind = 'sky';
            scene.screenSpaceCameraController.enableInputs = false;
            buildSky(station);
        } else if (kind !== 'free') {
            post({ type: 'camera', kind: 'free' });
        }
    }

    const eye = (station) => C.Cartesian3.fromDegrees(station.lon, station.lat, (station.altM ?? 0) + 500);

    /** Horizon ring and cardinal points around the observer. */
    function buildSky(station) {
        const frame = C.Transforms.eastNorthUpToFixedFrame(eye(station));
        const at = (az) => C.Matrix4.multiplyByPoint(frame, new C.Cartesian3(50000 * Math.sin(az), 50000 * Math.cos(az), 0), new C.Cartesian3());
        skyLines.removeAll();
        skyLabels.removeAll();
        addLine(skyLines, Array.from({ length: 73 }, (_, i) => at(i * Math.PI / 36)), 1.5, color('#80cbc4'), 0.9);
        const west = navigator.language?.startsWith('es') ? 'O' : 'W';
        ['N', 'NE', 'E', 'SE', 'S', `S${west}`, west, `N${west}`].forEach((text, i) => skyLabels.add({
            position: at(i * Math.PI / 4), text, font: `bold ${i % 2 ? 13 : 18}px sans-serif`, fillColor: color('#b2dfdb'),
            outlineColor: C.Color.BLACK, outlineWidth: 3, style: C.LabelStyle.FILL_AND_OUTLINE, verticalOrigin: C.VerticalOrigin.BOTTOM,
            horizontalOrigin: C.HorizontalOrigin.CENTER, disableDepthTestDistance: Number.POSITIVE_INFINITY,
        }));
        skyLines.show = skyLabels.show = true;
    }

    function updateCamera() {
        const sat = selected();
        if (cameraKind === 'follow') {
            if (!sat?.alive) return breakFollow();
            const position = sat.point.position;
            if (options.mode === '3D') {
                camera.lookAtTransform(C.Transforms.eastNorthUpToFixedFrame(position));
                if (C.Cartesian3.magnitude(camera.position) > 6e7) breakFollow();
            } else {
                const next = project(position);
                if (followPoint) {
                    camera.position.x += next.x - followPoint.x;
                    camera.position.y += next.y - followPoint.y;
                }
                followPoint = next;
            }
        } else if (cameraKind === 'sky') {
            const station = activeStation();
            if (!station || !sat?.alive) return breakFollow();
            const from = eye(station);
            const local = C.Matrix4.multiplyByPoint(C.Matrix4.inverseTransformation(C.Transforms.eastNorthUpToFixedFrame(from),
                new C.Matrix4()), sat.point.position, new C.Cartesian3());
            const el = C.Math.toDegrees(Math.asin(local.z / C.Cartesian3.magnitude(local)));
            const aspect = scene.canvas.clientWidth / Math.max(scene.canvas.clientHeight, 1);
            camera.frustum.fov = aspect < 1 ? C.Math.toRadians(100) : 2 * Math.atan(Math.tan(C.Math.toRadians(37)) * aspect);
            // The horizon stays in the lower part of the screen while the satellite is on it.
            const pitch = aspect < 1 ? Math.min(Math.max(el / 2, 15), 42) : Math.min(Math.max(el / 2, 12), 30);
            camera.setView({ destination: from, orientation: { heading: Math.atan2(local.x, local.y), pitch: C.Math.toRadians(pitch), roll: 0 } });
        }
    }

    function flyTo(id) {
        const sat = byId.get(id);
        if (!sat) return;
        const sim = simNow();
        compute(sat, sim);
        if (!sat.alive) return;
        release();
        unplaced = false;
        cameraKind = 'free';
        const p = subpoint(extrapolate(sat, sim, gmstAt(sim)));
        lookDown(C.Math.toDegrees(p.lon), C.Math.toDegrees(p.lat), Math.max(p.height * 3, 5000000), 1.2);
    }

    // ---- options, selection and picking ----

    function setMode(mode) {
        if (!['3D', '2D', 'COLUMBUS'].includes(mode)) return;
        options.mode = mode;
        const kind = cameraKind;
        camera.cancelFlight();
        release();
        if (mode === '2D') scene.morphTo2D(0);
        else if (mode === 'COLUMBUS') scene.morphToColumbusView(0);
        else scene.morphTo3D(0);
        scene.completeMorph();
        if (mode === '3D') goHome();
        cameraKind = 'free';
        if (kind === 'follow') setCamera('follow');
        else if (kind === 'sky') post({ type: 'camera', kind: 'free' });
        stale = true;
        overlaysDirty = true;
    }

    function setOptions(changes) {
        const { mode, ...rest } = changes;
        const imagery = options.imagery, lighting = options.lighting;
        for (const key of Object.keys(rest)) if (key in options) options[key] = rest[key];
        if (options.imagery !== imagery || options.lighting !== lighting) applyImagery();
        if (mode && mode !== options.mode) setMode(mode);
        refreshMarks();
    }

    function select(id) {
        selectedId = id;
        refreshMarks();
        if (!selected() && (cameraKind === 'follow' || cameraKind === 'sky')) breakFollow();
    }

    /** Nearest visible satellite to a point of the screen. */
    function pick(at) {
        const occluder = options.mode === '3D' ? new C.EllipsoidalOccluder(C.Ellipsoid.WGS84, camera.positionWC) : null;
        const screen = new C.Cartesian2();
        let best = null, bestDistance = PICK_RADIUS * PICK_RADIUS;
        for (const sat of sats) {
            if (!sat.alive || occluder && !occluder.isPointVisible(sat.point.position)) continue;
            if (!C.SceneTransforms.worldToWindowCoordinates(scene, sat.point.position, screen)) continue;
            const distance = (screen.x - at.x) ** 2 + (screen.y - at.y) ** 2;
            if (distance <= bestDistance) { best = sat; bestDistance = distance; }
        }
        return best?.id ?? null;
    }

    function markPlace(lon, lat) {
        placed = C.Cartesian3.fromDegrees(lon, lat, 100);
        placePoint.position = placed;
    }

    /** `{lat, lon}` starts with that place marked and seen from above, `{}` with none, `null` ends. */
    function setPlacing(start) {
        const before = placing;
        placing = !!start;
        if (placing !== before) applyImagery();
        placed = null;
        if (!placing) return;
        if (cameraKind !== 'free') {
            const sky = cameraKind === 'sky';
            breakFollow();
            if (sky) goHome();
        }
        if (Number.isFinite(start.lat) && Number.isFinite(start.lon)) {
            unplaced = false;
            markPlace(start.lon, start.lat);
            lookDown(start.lon, start.lat, 2500000, 0);
        }
    }

    function place(at) {
        const ground = camera.pickEllipsoid(at, C.Ellipsoid.WGS84);
        if (!ground) return;                    // the sky
        const p = C.Cartographic.fromCartesian(ground), lat = C.Math.toDegrees(p.latitude), lon = C.Math.toDegrees(p.longitude);
        markPlace(lon, lat);
        post({ type: 'place', lat, lon });
    }

    function watchInput() {
        new C.ScreenSpaceEventHandler(scene.canvas).setInputAction((event) => {
            if (placing) return place(event.position);
            const id = pick(event.position);
            select(id);
            post({ type: 'pick', id });
        }, C.ScreenSpaceEventType.LEFT_CLICK);
        // The sky view does not let the camera move: dragging leaves it.
        let down = null;
        scene.canvas.addEventListener('pointerdown', (e) => {
            unplaced = false;
            down = { x: e.clientX, y: e.clientY };
        });
        scene.canvas.addEventListener('pointerup', () => { down = null; });
        scene.canvas.addEventListener('pointermove', (e) => {
            if (cameraKind === 'sky' && down && Math.hypot(e.clientX - down.x, e.clientY - down.y) > 30) {
                down = null;
                breakFollow();
                goHome();
            }
        });
    }

    // ---- imagery ----

    function tileLayer(source, credit) {
        const provider = new C.UrlTemplateImageryProvider({ url: source.url, maximumLevel: source.maximumLevel, subdomains: source.subdomains,
            credit });
        const imagery = options.imagery;
        let reported = false;
        provider.errorEvent.addEventListener(() => {
            tilesError++;
            if (!reported) reportError(`map tiles not available: ${imagery}`);
            reported = true;
        });
        return new C.ImageryLayer(provider);
    }

    /** The offline map is always below; an online one covers it as far as its tiles arrive. */
    function applyImagery() {
        for (const layer of onlineLayers) scene.imageryLayers.remove(layer);
        onlineLayers = [];
        if (!(options.imagery in IMAGERY)) options.imagery = 'offline';
        const source = IMAGERY[options.imagery], lit = options.lighting && !placing;     // a place has to be found also at night
        let credit = source.credit;
        if (source.url) {
            onlineLayers.push(tileLayer(source, source.credit));
            if (lit) {
                const night = tileLayer(NIGHT, 'NASA EOSDIS GIBS');
                night.dayAlpha = 0;
                night.nightAlpha = 0.8;          // the chosen map stays faintly visible below the lights
                night.brightness = 2.5;
                onlineLayers.push(night);
                credit += ' · Night lights: NASA EOSDIS GIBS';
            }
        }
        for (const layer of onlineLayers) scene.imageryLayers.add(layer);
        scene.globe.enableLighting = lit;
        document.getElementById('credits').textContent = credit;
    }

    // ---- loop ----

    function frame() {
        frameRequest = 0;
        if (!visible) return;
        frameMs = Math.min(performance.now() - frameAt, 1000);
        frameAt = performance.now();
        try {
            const sim = simNow(), gmst = gmstAt(sim);
            viewer.clock.currentTime = C.JulianDate.fromDate(new Date(sim));
            viewer.resize();
            updateSatellites(sim, gmst);
            updateCamera();
            updateStations();
            updateOverlays(sim, gmst);
            viewer.render();
            lastSim = sim;
        } catch (e) {
            reportError(e);
            console.error(e);
        }
        const now = performance.now();
        frames++;
        if (now - fpsSince >= 1000) {
            fps = Math.round(frames * 1000 / (now - fpsSince));
            frames = 0;
            fpsSince = now;
        }
        schedule();
    }

    function schedule() {
        if (visible && !frameRequest) frameRequest = requestAnimationFrame(frame);
    }

    function setVisible(value) {
        visible = value;
        if (value) {
            stale = true;
            frames = 0;
            fpsSince = performance.now();
            schedule();
        } else {
            cancelAnimationFrame(frameRequest);
            frameRequest = 0;
            fps = 0;
        }
    }

    async function init() {
        satjs = await import('./lib/satellite/satellite.js');
        C = window.Cesium;
        const ratio = window.devicePixelRatio || 1;
        viewer = new C.CesiumWidget('map', {
            baseLayer: false, useDefaultRenderLoop: false, showRenderLoopErrors: false, creditContainer: 'cesium-credits', msaaSamples: 2,
            useBrowserRecommendedResolution: false,
        });
        webgl = true;
        ({ scene, camera } = viewer);
        viewer.resolutionScale = Math.min(ratio, 2) / ratio;
        scene.renderError.addEventListener((_, e) => reportError(e));
        scene.canvas.addEventListener('webglcontextlost', () => { webgl = false; reportError('WebGL context lost'); });
        const g = scene.globe;
        g.depthTestAgainstTerrain = true;
        g.showGroundAtmosphere = false;         // it turns the night side black: the map must stay readable under a satellite at night
        g.baseColor = color('#0b1a2e');
        // Day and night at every zoom level, not only from far away.
        g.lightingFadeOutDistance = g.nightFadeOutDistance = 1;
        g.lightingFadeInDistance = g.nightFadeInDistance = 2;
        scene.imageryLayers.add(new C.ImageryLayer(await C.TileMapServiceImageryProvider.fromUrl(
            C.buildModuleUrl('Assets/Textures/NaturalEarthII'))));
        lines = scene.primitives.add(new C.PolylineCollection());
        orbitLines = scene.primitives.add(new C.PolylineCollection());
        skyLines = scene.primitives.add(new C.PolylineCollection({ show: false }));
        nadirLine = addLine(lines, [], 1, C.Color.WHITE, 0.55);
        sightLine = addLine(lines, [], 2, color('#69f0ae'));
        points = scene.primitives.add(new C.PointPrimitiveCollection());
        stationPoints = scene.primitives.add(new C.PointPrimitiveCollection());
        stationLabels = scene.primitives.add(new C.LabelCollection());
        placePoint = scene.primitives.add(new C.PointPrimitiveCollection()).add({ show: false, pixelSize: 14, color: color('#ffd54f'),
            outlineColor: C.Color.BLACK, outlineWidth: 2, disableDepthTestDistance: Number.POSITIVE_INFINITY });
        skyLabels = scene.primitives.add(new C.LabelCollection({ show: false }));
        labels = scene.primitives.add(new C.LabelCollection());
        applyImagery();
        watchInput();
        viewer.resize();
        goHome();
        ready = true;
        for (const [fn, args] of queue.splice(0)) run(fn, args);
        fpsSince = performance.now();
        frame();
        post({ type: 'ready' });
    }

    function run(fn, args) {
        try {
            fn(...args);
        } catch (e) {
            reportError(e);
            console.error(e);
        }
    }

    const api = {
        setSatellites, setStations, select, setOptions, flyTo, setVisible, setPlacing, camera: setCamera,
        setClock(epochMs, rate) {
            clockEpoch = epochMs;
            clockRate = rate;
            clockT0 = performance.now();
            stale = true;
            overlaysDirty = true;
        },
    };
    window.globe = Object.fromEntries(Object.entries(api).map(([name, fn]) =>
        [name, (...args) => ready ? run(fn, args) : void queue.push([fn, args])]));
    window.globe.stats = () => ({ fps, satellites: sats.length, webgl, tilesError });
    // For the tests in tools/test_globe: what is really on the screen.
    window.globe.inspect = (id) => {
        const sat = byId.get(id);
        const at = sat?.alive ? C.SceneTransforms.worldToWindowCoordinates(scene, sat.point.position) : null;
        return {
            simMs: lastSim, selected: selectedId, camera: cameraKind, mode: options.mode, frame: scene?.frameState.frameNumber,
            height: camera?.positionCartographic.height, position: sat?.alive ? C.Cartesian3.clone(sat.point.position) : null,
            screen: at ? { x: at.x, y: at.y } : null, placed: !!placePoint?.show,
        };
    };

    init().catch((e) => {
        reportError(e);
        console.error(e);
    });
})();
