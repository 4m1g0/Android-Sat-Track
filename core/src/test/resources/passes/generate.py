"""Writes skyfield.json. Needs skyfield, sgp4 and numpy: python generate.py <folder for de421.bsp> <output>."""
import json, math, sys
from datetime import datetime, timezone
import numpy as np
from sgp4.api import Satrec, WGS72
from skyfield.api import Loader, EarthSatellite, wgs84

load = Loader(sys.argv[1])
ts = load.timescale()
eph = load('de421.bsp')
earth = eph['earth']
T0 = datetime(2026, 3, 1, tzinfo=timezone.utc).timestamp()
DAY = 86400.0
EPOCH = T0 + 6 * 3600

def at(t):
    # Days apart from seconds: ts.utc counts leap seconds in a plain count of seconds since 1970.
    d, s = np.divmod(t, DAY)
    return ts.utc(1970, 1, 1 + d, 0, 0, s)

def unix(t):
    return (t.utc_datetime() - datetime(1970, 1, 1, tzinfo=timezone.utc)).total_seconds()

def el_(name, nid, mm, ecc, inc, raan, argp, ma, bstar=0.0, ndot=0.0):
    return dict(name=name, noradId=nid, epochMs=EPOCH * 1000, meanMotion=mm, eccentricity=ecc, inclination=inc, raan=raan,
                argPerigee=argp, meanAnomaly=ma, bstar=bstar, meanMotionDot=ndot)

gmst = at(EPOCH).gmst * 15
sats = [
    el_('ISS', 25544, 15.4923, 0.0006, 51.64, 120.0, 80.0, 280.0, 2.5e-4, 1.4e-4),
    el_('SSO', 52740, 15.1512, 0.0011, 97.43, 135.0, 200.0, 160.0, 3.1e-4, 8.0e-5),
    el_('MOLNIYA', 40000, 2.00603, 0.7205, 63.4, 210.0, 270.0, 15.0, 1.0e-4),
    el_('GPS', 41000, 2.00562, 0.0083, 55.1, 75.0, 45.0, 10.0),
    el_('GEO', 42000, 1.00272, 0.0002, 0.05, 0.0, 0.0, (gmst + 15.0) % 360),
    el_('OLDLEO', 7530, 12.5369, 0.0012, 101.99, 60.0, 130.0, 20.0, 5.0e-5, -3.0e-7),
    el_('GTO', 43000, 2.2700, 0.7280, 7.0, 40.0, 180.0, 0.0, 2.0e-4),
    el_('LOW', 60000, 15.9500, 0.0009, 97.0, 250.0, 90.0, 0.0, 6.0e-4, 1.0e-3),
]
stations = [dict(name='Madrid', lat=40.4168, lon=-3.7038, altM=650.0), dict(name='Svalbard', lat=78.2, lon=15.4, altM=450.0),
            dict(name='CapeTown', lat=-33.9249, lon=18.4241, altM=25.0)]

def make(e):
    s = Satrec()
    k = 2 * math.pi
    s.sgp4init(WGS72, 'i', e['noradId'], e['epochMs'] / 1000 / DAY + 2440587.5 - 2433281.5, e['bstar'], e['meanMotionDot'] * k / 1440 ** 2, 0.0,
               e['eccentricity'], math.radians(e['argPerigee']), math.radians(e['inclination']), math.radians(e['meanAnomaly']),
               e['meanMotion'] * k / 1440, math.radians(e['raan']))
    return EarthSatellite.from_satrec(s, ts)

models = [make(e) for e in sats]
places = [wgs84.latlon(s['lat'], s['lon'], s['altM']) for s in stations]

def altaz(i, j, t):
    return (models[i] - places[j]).at(at(t)).altaz()

def alt(i, j, t):
    return altaz(i, j, t)[0].degrees

def cross(i, j, mask, below, above):
    while abs(above - below) > 0.002:
        m = (below + above) / 2
        if alt(i, j, m) >= mask:
            above = m
        else:
            below = m
    return above

def sun_el(j, t):
    return (earth + places[j]).at(at(t)).observe(eph['sun']).apparent().altaz()[0].degrees

passes = []
start, end = T0, T0 + 3 * DAY
for i, e in enumerate(sats):
    for j, s in enumerate(stations):
        for mask in ([0.0, 10.0] if e['meanMotion'] > 10 else [0.0]):
            # Sampled every 5 s (30 s for slow ones) to find the intervals, so that none depends on the heuristics of find_events.
            step = 5.0 if e['meanMotion'] > 10 else 30.0
            grid = np.arange(start - 2 * DAY, end + 2 * DAY + step, step)
            els = alt(i, j, grid)
            up = els >= mask
            if up.all():
                k = (grid >= start) & (grid <= end)
                top = grid[k][np.argmax(els[k])]
                passes.append(dict(sat=i, station=j, mask=mask, continuous=True, aos=start * 1000, los=end * 1000, tca=top * 1000,
                                   maxEl=float(els[k].max())))
                continue
            edges = np.flatnonzero(np.diff(up.astype(int)))
            rises = [k for k in edges if not up[k]]
            for r in rises:
                sets = [k for k in edges if k > r and up[k]]
                if not sets:
                    continue
                f = sets[0]
                aos = cross(i, j, mask, grid[r], grid[r + 1])
                los = cross(i, j, mask, grid[f + 1], grid[f])
                if los < start or aos > end:
                    continue
                k = r + 1 + np.argmax(els[r + 1:f + 1])
                fine = np.linspace(grid[k] - step, grid[k] + step, 2001)
                fe = alt(i, j, fine)
                m = np.argmax(fe)
                p = dict(sat=i, station=j, mask=mask, continuous=False, aos=aos * 1000, los=los * 1000, tca=float(fine[m]) * 1000,
                         maxEl=float(fe[m]))
                g = np.append(np.arange(aos, los, 10.0), los)
                lit = (models[i].at(at(g)).is_sunlit(eph)) & (alt(i, j, g) >= mask)
                dark = sun_el(j, g)
                sure = lit & (dark < -6.2)
                if np.any(sure[:-2] & sure[1:-1] & sure[2:]):
                    p['visible'] = True
                elif not np.any(lit & (dark < -5.8)):
                    p['visible'] = False
                passes.append(p)
        # find_events of Skyfield must not see passes that the sampling missed.
        t, ev = models[i].find_events(places[j], at(start), at(end), altitude_degrees=0.0)
        for x, kind in zip(t, ev):
            if kind == 1 and alt(i, j, unix(x)) >= 0:
                u = unix(x) * 1000
                assert any(p['sat'] == i and p['station'] == j and p['mask'] == 0 and p['aos'] - 2000 <= u <= p['los'] + 2000 for p in passes), \
                    (e['name'], s['name'], u)

rng = np.random.default_rng(1)
looks = []
for i in range(len(sats)):
    for j in range(len(stations)):
        for t in rng.uniform(start, end, 8):
            t = round(float(t), 3)
            a, z, d = altaz(i, j, t)
            rate = altaz(i, j, t + 0.5)[2].km - altaz(i, j, t - 0.5)[2].km
            lit = [bool(models[i].at(at(t + o)).is_sunlit(eph)) for o in (-10, 0, 10)]
            look = dict(sat=i, station=j, t=t * 1000, az=z.degrees, el=a.degrees, range=d.km, rangeRate=rate)
            if len(set(lit)) == 1:
                look['sunlit'] = lit[1]
            looks.append(look)

bodies = []
for j in range(len(stations)):
    for t in rng.uniform(T0 - 3 * 365 * DAY, T0 + 4 * 365 * DAY, 60):
        t = round(float(t), 3)
        b = dict(station=j, t=t * 1000)
        for name in ('sun', 'moon'):
            a, z, _ = (earth + places[j]).at(at(t)).observe(eph[name]).apparent().altaz()
            b[name + 'Az'], b[name + 'El'] = z.degrees, a.degrees
        bodies.append(b)

json.dump(dict(fromMs=start * 1000, toMs=end * 1000, stations=stations, satellites=sats, passes=passes, looks=looks, bodies=bodies),
          open(sys.argv[2], 'w'), indent=None, separators=(',', ':'))
print(len(passes), 'passes', sum(p['continuous'] for p in passes), 'continuous')
