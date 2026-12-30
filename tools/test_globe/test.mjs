// Drives the globe page in headless Chrome through the DevTools protocol. Needs Node 22 and google-chrome; run tools/fetch_globe.sh first.
// Usage: node tools/test_globe/test.mjs [screenshot folder]      GLOBE_GPU=1 uses the real GPU (for frame rates), GLOBE_ONLINE=1 tries online maps.
import { spawn } from 'node:child_process';
import { createReadStream, existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { createServer } from 'node:http';
import { tmpdir } from 'node:os';
import { extname, join, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const assets = resolve(fileURLToPath(import.meta.url), '../../../app/src/main/assets');
const shots = resolve(process.argv[2] ?? mkdtempSync(join(tmpdir(), 'globe-shots-')));
mkdirSync(shots, { recursive: true });
const satjs = await import(pathToFileURL(join(assets, 'globe/lib/satellite/satellite.js')));
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
let failures = 0;
const check = (ok, what) => {
    console.log(`${ok ? 'ok  ' : 'FAIL'} ${what}`);
    if (!ok) failures++;
};

// ---- test data ----

const T = Date.UTC(2026, 11, 24, 12);
const omm = (id, meanMotion, inclination, eccentricity, raan, anomaly) => ({
    OBJECT_NAME: `SAT ${id}`, OBJECT_ID: '2026-001A', EPOCH: '2026-12-24T06:00:00.000000', MEAN_MOTION: meanMotion, ECCENTRICITY: eccentricity,
    INCLINATION: inclination, RA_OF_ASC_NODE: raan, ARG_OF_PERICENTER: 270, MEAN_ANOMALY: anomaly, EPHEMERIS_TYPE: 0, CLASSIFICATION_TYPE: 'U',
    NORAD_CAT_ID: id, ELEMENT_SET_NO: 999, REV_AT_EPOCH: 1, BSTAR: 0.0001, MEAN_MOTION_DOT: 0.00001, MEAN_MOTION_DDOT: 0,
});
const sample = [
    { id: 'iss', name: 'ISS (ZARYA)', color: '#40c4ff', omm: omm(25544, 15.49, 51.64, 0.0006, 120, 30) },
    { id: 'sso', name: 'FOSSASAT-2E', color: '#ffab40', omm: omm(50001, 15.2, 97.5, 0.001, 80, 200) },
    { id: 'geo', name: 'GEO', color: '#e040fb', omm: omm(40001, 1.0027, 0.05, 0.0002, 10, 100) },
    { id: 'mol', name: '<img src=x onerror=alert(1)>', color: '#69f0ae', omm: omm(40002, 2.006, 63.4, 0.72, 200, 10) },
];
const synthetic = Array.from({ length: 15000 }, (_, i) => ({
    id: `s${i}`, name: `SYN ${i}`, color: ['#40c4ff', '#ffab40', '#b0bec5', '#69f0ae'][i % 4],
    omm: omm(60000 + i, 14.2 + (i % 130) / 100, [53, 70, 97.6, 43, 86][i % 5], 0.0005, (i * 137.508) % 360, (i * 71.3) % 360),
}));
const station = { name: 'Madrid', lat: 40.42, lon: -3.7, altM: 650, active: true };

/** Earth fixed position in metres, computed here and not by the page. */
function expected(elements, ms) {
    // Date has whole milliseconds only: interpolate, or a moving clock would look up to 8 m off.
    const at = (whole) => {
        const date = new Date(whole), state = satjs.propagate(satjs.json2satrec(elements), date);
        return satjs.eciToEcf(state.position, satjs.gstime(date));
    };
    const a = at(Math.floor(ms)), b = at(Math.floor(ms) + 1), f = ms - Math.floor(ms);
    const axis = (k) => (a[k] + (b[k] - a[k]) * f) * 1000;
    return { x: axis('x'), y: axis('y'), z: axis('z') };
}
const distanceKm = (a, b) => Math.hypot(a.x - b.x, a.y - b.y, a.z - b.z) / 1000;

function elevation(elements, ms) {
    const date = new Date(ms), state = satjs.propagate(satjs.json2satrec(elements), date);
    const observer = { latitude: satjs.degreesToRadians(station.lat), longitude: satjs.degreesToRadians(station.lon), height: station.altM / 1000 };
    return satjs.radiansToDegrees(satjs.ecfToLookAngles(observer, satjs.eciToEcf(state.position, satjs.gstime(date))).elevation);
}

/** First pass of at least [minEl] degrees after T. */
function findPass(elements, minEl) {
    let from = null, max = 0, tca = 0;
    for (let ms = T; ms < T + 3 * 86400000; ms += 10000) {
        const el = elevation(elements, ms);
        if (el > 0) {
            from ??= ms;
            if (el > max) [max, tca] = [el, ms];
        } else if (from) {
            if (max >= minEl) return { fromMs: from, toMs: ms, tca, max };
            [from, max] = [null, 0];
        }
    }
    throw new Error('no pass');
}

// ---- server and browser ----

const types = { '.html': 'text/html', '.js': 'text/javascript', '.css': 'text/css', '.json': 'application/json', '.jpg': 'image/jpeg',
    '.png': 'image/png', '.xml': 'application/xml', '.wasm': 'application/wasm' };
const server = createServer((request, response) => {
    const file = join(assets, decodeURIComponent(new URL(request.url, 'http://x').pathname));
    if (!file.startsWith(assets) || !existsSync(file) || !statSync(file).isFile()) return response.writeHead(404).end();
    response.writeHead(200, { 'content-type': types[extname(file)] ?? 'application/octet-stream' });
    createReadStream(file).pipe(response);
});
await new Promise((r) => server.listen(0, '127.0.0.1', r));
const base = `http://127.0.0.1:${server.address().port}`;

const profile = mkdtempSync(join(tmpdir(), 'globe-chrome-'));
const gl = process.env.GLOBE_GPU ? ['--use-angle=gl-egl', '--ignore-gpu-blocklist'] : ['--use-angle=swiftshader', '--enable-unsafe-swiftshader'];
const chrome = spawn('google-chrome', ['--headless=new', '--remote-debugging-port=0', `--user-data-dir=${profile}`, '--no-first-run',
    '--disable-extensions', ...gl, 'about:blank'], { stdio: 'ignore' });
const portFile = join(profile, 'DevToolsActivePort');
for (let i = 0; i < 100 && !existsSync(portFile); i++) await sleep(100);
await sleep(200);
const port = readFileSync(portFile, 'utf8').split('\n')[0];
const target = (await (await fetch(`http://127.0.0.1:${port}/json`)).json()).find((t) => t.type === 'page');
const socket = new WebSocket(target.webSocketDebuggerUrl);
await new Promise((r) => socket.addEventListener('open', r));

const pending = new Map(), errors = [];
let serial = 0;
const send = (method, params = {}) => new Promise((ok, fail) => {
    pending.set(++serial, { ok, fail });
    socket.send(JSON.stringify({ id: serial, method, params }));
});
socket.addEventListener('message', ({ data }) => {
    const message = JSON.parse(data);
    if (message.id) {
        const { ok, fail } = pending.get(message.id);
        pending.delete(message.id);
        return message.error ? fail(new Error(message.error.message)) : ok(message.result);
    }
    const p = message.params;
    if (message.method === 'Runtime.exceptionThrown') errors.push(p.exceptionDetails.exception?.description ?? p.exceptionDetails.text);
    if (message.method === 'Runtime.consoleAPICalled' && p.type === 'error') errors.push(p.args.map((a) => a.value ?? a.description).join(' '));
    if (message.method === 'Log.entryAdded' && p.entry.level === 'error') errors.push(`${p.entry.text} ${p.entry.url ?? ''}`);
    if (message.method === 'Page.javascriptDialogOpening') errors.push(`dialog opened: ${p.message}`);
});

const run = async (expression) => {
    const { result, exceptionDetails } = await send('Runtime.evaluate', { expression, returnByValue: true, awaitPromise: true });
    if (exceptionDetails) throw new Error(exceptionDetails.exception?.description ?? exceptionDetails.text);
    return result.value;
};
const call = (name, ...args) => run(`globe.${name}(...${JSON.stringify(args)})`);
const inspect = (id) => run(`globe.inspect(${JSON.stringify(id)})`);
const stats = () => run('globe.stats()');
const messages = () => run('__messages.splice(0)');
/** Waits for [n] frames of the page. */
async function settle(n = 3) {
    const start = (await inspect()).frame;
    for (let i = 0; i < 600 && (await inspect()).frame < start + n; i++) await sleep(50);
}
async function shot(name, wait = 1500) {
    await sleep(wait);
    await settle();
    const { data } = await send('Page.captureScreenshot', { format: 'png' });
    writeFileSync(join(shots, `${name}.png`), Buffer.from(data, 'base64'));
}
async function click(x, y) {
    for (const type of ['mousePressed', 'mouseReleased']) await send('Input.dispatchMouseEvent', { type, x, y, button: 'left', clickCount: 1 });
    await settle();
}
async function tap(x, y) {
    await send('Input.dispatchTouchEvent', { type: 'touchStart', touchPoints: [{ x, y }] });
    await send('Input.dispatchTouchEvent', { type: 'touchEnd', touchPoints: [] });
    await settle();
}

try {
    for (const domain of ['Runtime', 'Log', 'Page']) await send(`${domain}.enable`);
    await send('Emulation.setDeviceMetricsOverride', { width: 412, height: 800, deviceScaleFactor: 2, mobile: true });
    await send('Emulation.setTouchEmulationEnabled', { enabled: true });
    // A host object, and calls made before the page is ready.
    await send('Page.addScriptToEvaluateOnNewDocument', { source: `window.__messages = [];
        window.host = { postMessage: (m) => __messages.push(JSON.parse(m)) };
        document.addEventListener('DOMContentLoaded', () => {
            globe.setClock(${T}, 0);
            globe.setStations([${JSON.stringify(station)}]);
            globe.setSatellites(${JSON.stringify(sample)});
        });` });
    await send('Page.navigate', { url: `${base}/globe/index.html` });
    const seen = [];
    for (let i = 0; i < 300 && !seen.some((m) => m.type === 'ready'); i++) {
        await sleep(100);
        seen.push(...await run('window.__messages?.splice(0) ?? []'));
    }
    check(seen.some((m) => m.type === 'ready'), 'ready arrives');
    await settle(5);
    let s = await stats();
    check(s.webgl && s.satellites === 4, `queued calls were applied: ${JSON.stringify(s)}`);

    // Position against an independent computation, with time stopped, running fast and backwards.
    for (const sat of sample) {
        const info = await inspect(sat.id);
        const off = distanceKm(info.position, expected(sat.omm, info.simMs));
        check(info.simMs === T && off < 0.001, `position of ${sat.id} at a given time: ${off.toExponential(1)} km off`);
    }
    await call('setClock', T, 1000);
    await sleep(1500);
    let info = await inspect('iss');
    check(info.simMs > T + 500000 && distanceKm(info.position, expected(sample[0].omm, info.simMs)) < 0.001, 'rate 1000 follows the clock');
    await call('setClock', T, -100);
    await settle();
    const first = (await inspect()).simMs;
    await sleep(700);
    await settle(2);            // with software rendering 700 ms may pass without a frame
    info = await inspect('iss');
    const off = distanceKm(info.position, expected(sample[0].omm, info.simMs));
    check(info.simMs < first && first <= T && off < 0.001,
        `time runs backwards: ${first - T} ms then ${info.simMs - T} ms from the start, ${off.toExponential(1)} km off`);
    await call('setClock', T, 0);

    // Picking.
    await call('camera', 'home');
    await settle();
    const pass = findPass(sample[0].omm, 40);
    await call('setClock', pass.tca, 0);
    await settle();
    let at = (await inspect('iss')).screen;
    await messages();
    await click(at.x + 15, at.y + 10);
    let picked = (await messages()).filter((m) => m.type === 'pick');
    check(picked.at(-1)?.id === 'iss' && (await inspect()).selected === 'iss', `click 18 px from the ISS picks it: ${JSON.stringify(picked)}`);
    await click(15, 15);
    picked = (await messages()).filter((m) => m.type === 'pick');
    check(picked.at(-1)?.id === null && (await inspect()).selected === null, 'click on nothing gives null');
    await tap(at.x - 12, at.y + 12);
    picked = (await messages()).filter((m) => m.type === 'pick');
    check(picked.at(-1)?.id === 'iss', `touch 17 px from the ISS picks it: ${JSON.stringify(picked)}`);

    // Choosing a place, in the three projections. The camera is over the starting point, so the centre of the screen is that point.
    for (const mode of ['3D', '2D', 'COLUMBUS']) {
        await call('setOptions', { mode });
        await call('setPlacing', { lat: 28.1, lon: -15.4 });
        await settle(5);
        check((await inspect()).placed, `${mode}: the starting place is marked`);
        await messages();
        await tap(206, 400);
        await sleep(400);       // two quick taps would be a double tap
        await click(206, 340);
        const got = await messages(), [a, b] = got.filter((m) => m.type === 'place');
        check(a && Math.abs(a.lat - 28.1) < 0.1 && Math.abs(a.lon + 15.4) < 0.1, `${mode}: a tap gives the coordinates: ${JSON.stringify(a)}`);
        check(b && b.lat > a.lat + 0.5 && Math.abs(b.lon + 15.4) < 0.1, `${mode}: a click further up is further north: ${JSON.stringify(b)}`);
        check(!got.some((m) => m.type === 'pick'), `${mode}: no satellite is picked meanwhile`);
        if (mode === '3D') {
            await shot('placing');
            await call('camera', 'home');
            await settle();
            await messages();
            await click(5, 5);
            check(!(await messages()).some((m) => m.type === 'place'), 'a click on the sky gives no place');
        }
        await call('setPlacing', null);
        await settle();
        check(!(await inspect()).placed, `${mode}: the mark goes away`);
    }
    await call('setOptions', { mode: '3D' });
    await settle(5);

    // Selection, pass arc, options.
    await call('select', 'iss');
    await call('setOptions', { passArc: { fromMs: pass.fromMs, toMs: pass.toMs }, tracks: 2 });
    await shot('3d-selected');
    await call('setOptions', { orbits: 'all', footprints: 'all', labels: 'all' });
    await shot('3d-all');
    await call('setOptions', { orbits: 'selected', footprints: 'selected', labels: 'selected' });
    for (const mode of ['2D', 'COLUMBUS', '3D']) {
        await call('setOptions', { mode });
        await settle(5);
        check((await inspect()).mode === mode, `mode ${mode}`);
        await shot(`mode-${mode}`);
    }

    // Cameras.
    for (const kind of ['free', 'follow', 'station', 'sky', 'home']) {
        await call('camera', kind);
        await settle(5);
        info = await inspect('iss');
        const expect = kind === 'home' ? 'free' : kind;
        const centred = info.screen && Math.hypot(info.screen.x - 206, info.screen.y - 400) < 30;
        const onScreen = info.screen && info.screen.x >= 0 && info.screen.x <= 412 && info.screen.y >= 0 && info.screen.y <= 800;
        check(info.camera === expect && (kind !== 'follow' || centred) && (kind !== 'sky' || onScreen),
            `camera ${kind}: ${info.camera}, satellite at ${JSON.stringify(info.screen)}`);
        await shot(`camera-${kind}`);
    }
    await call('setClock', pass.tca, 10);
    await call('camera', 'follow');
    await sleep(1500);
    info = await inspect('iss');
    check(info.camera === 'follow' && Math.hypot(info.screen.x - 206, info.screen.y - 400) < 30, 'follow stays centred while time runs');
    for (const mode of ['2D', 'COLUMBUS']) {
        await call('setOptions', { mode });
        await settle(5);
        const before = (await inspect('iss')).screen;
        await sleep(2000);
        const after = (await inspect('iss')).screen;
        check(before && after && Math.hypot(after.x - before.x, after.y - before.y) < 10, `follow in ${mode} stays in place`);
        await shot(`follow-${mode}`, 0);
    }
    await call('setOptions', { mode: '3D' });
    await call('setClock', pass.tca, 0);
    await call('camera', 'sky');
    await settle();
    await messages();
    await send('Input.dispatchMouseEvent', { type: 'mousePressed', x: 200, y: 600, button: 'left', clickCount: 1 });
    for (const x of [240, 280]) await send('Input.dispatchMouseEvent', { type: 'mouseMoved', x, y: 600, button: 'left', buttons: 1 });
    await send('Input.dispatchMouseEvent', { type: 'mouseReleased', x: 280, y: 600, button: 'left', clickCount: 1 });
    await settle();
    check((await messages()).some((m) => m.type === 'camera' && m.kind === 'free'), 'dragging breaks the sky camera and tells the host');
    await call('select', 'iss');
    await sleep(2000);          // let the inertia of that drag die out
    await call('flyTo', 'geo');
    await sleep(2500);
    await settle();
    info = await inspect('geo');
    check(info.screen && Math.hypot(info.screen.x - 206, info.screen.y - 400) < 40,
        `flyTo looks at the satellite: ${JSON.stringify(info.screen)}, camera ${(info.height / 1000).toFixed(0)} km up`);

    // Other imagery, night side.
    await call('select', null);
    await call('setOptions', { passArc: null });
    if (process.env.GLOBE_ONLINE) {
        const before = errors.length;
        await call('camera', 'home');
        await call('select', 'iss');
        for (const imagery of ['bluemarble', 'satellite', 'streets', 'dark']) {
            await call('setOptions', { imagery });
            await shot(`imagery-${imagery}`, 6000);
        }
        await call('setClock', Date.UTC(2026, 11, 24, 23), 0);
        await call('setOptions', { imagery: 'bluemarble' });
        await shot('night', 8000);
        console.log(`     tile errors with online maps: ${(await stats()).tilesError}`);
        errors.splice(before);          // a tile that does not arrive is not a failure of the page
        await call('setOptions', { imagery: 'offline' });
    }

    // Visibility.
    await call('setVisible', false);
    await sleep(300);
    const stopped = (await inspect()).frame;
    await sleep(700);
    check((await inspect()).frame === stopped && (await stats()).fps === 0, 'setVisible(false) stops the frames');
    await call('setVisible', true);
    await sleep(500);
    check((await inspect()).frame > stopped, 'setVisible(true) starts them again');

    // 15,000 satellites.
    await call('setClock', T, 1);
    await call('camera', 'home');
    await run(`window.__synthetic = ${JSON.stringify(synthetic)}; 0`);
    const loading = await run('(() => { const t = performance.now(); globe.setSatellites(__synthetic); return performance.now() - t; })()');
    await run('(() => { const t = performance.now(); globe.setSatellites(__synthetic); window.__again = performance.now() - t; })()');
    console.log(`     setSatellites(15000): ${loading.toFixed(0)} ms, again with the same elements ${(await run('__again')).toFixed(0)} ms`);
    await call('select', 's7');
    await sleep(8000);
    s = await stats();
    check(s.satellites === 15000, `15000 satellites, ${s.fps} fps (${process.env.GLOBE_GPU ? 'GPU' : 'software rendering'})`);
    // Points that would move less than half a pixel are not rewritten, which is the error allowed at normal speed.
    const halfPixel = 0.5 * (await inspect()).height / 1000 / 800;
    for (const [rate, limit] of [[1, halfPixel], [1000, 100]]) {
        await call('setClock', T, rate);
        await sleep(4000);
        let worst = 0;
        for (let i = 0; i < 15000; i += 997) {
            info = await inspect(`s${i}`);
            worst = Math.max(worst, distanceKm(info.position, expected(synthetic[i].omm, info.simMs)));
        }
        info = await inspect('s7');
        const own = distanceKm(info.position, expected(synthetic[7].omm, info.simMs));
        check(worst < limit && own < 0.001, `rate ${rate}: others off by up to ${worst.toFixed(2)} km (limit ${limit.toFixed(1)}), `
            + `selected ${own.toExponential(1)} km, ${(await stats()).fps} fps`);
    }
    await call('setClock', T, 1);
    await shot('many', 500);
    await call('setSatellites', sample);
    await call('select', 'iss');
    await settle();

    check(errors.length === 0, `no console errors${errors.length ? `:\n${[...new Set(errors)].slice(0, 10).join('\n')}` : ''}`);
    const posted = (await messages()).filter((m) => m.type === 'error');
    check(posted.length === 0 || !!process.env.GLOBE_ONLINE, `no errors sent to the host: ${JSON.stringify(posted.slice(0, 5))}`);
} finally {
    socket.close();
    chrome.kill();
    server.close();
    await sleep(500);
    rmSync(profile, { recursive: true, force: true });
}
console.log(`screenshots in ${shots}`);
console.log(failures ? `${failures} FAILED` : 'all passed');
process.exit(failures ? 1 : 0);
