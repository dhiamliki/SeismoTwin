import { useEffect, useMemo, useRef, useState } from 'react'
import maplibregl from 'maplibre-gl'
import 'maplibre-gl/dist/maplibre-gl.css'
import './App.css'

const MONASTIR = [10.8113, 35.7643]

// Damage-state ordering used by the replay — part of the derive() contract, do not change.
const DMG_ORDER = { SAFE: 0, MINOR: 1, MODERATE: 2, MAJOR: 3, COLLAPSED: 4 }

// 3D building palette on the dark ops theme. Pre-quake (no DAMAGE event applied yet) = neutral
// slate so the city reads as a city; then a SAFE→COLLAPSED ramp keyed on worst-damage-so-far.
const NEUTRAL_BUILDING = '#39414f'
const DMG3D_COLORS = { 0: '#2c9c8f', 1: '#eab308', 2: '#f97316', 3: '#ef4444', 4: '#0b0e16' }
const DEFAULT_HEIGHT_M = 9

const SPEEDS = [
  { label: '1×', v: 4 },
  { label: '2×', v: 8 },
  { label: '4×', v: 16 },
  { label: '8×', v: 32 },
]

// ---- Pure replay: derive cumulative map state for a given (float) cursor ----
// Every field is recomputed from scratch each call, so scrubbing backward is correct.
function derive(events, cursor, hospitalCoords, buildingCoords) {
  const worstDmg = {}
  const blocked = new Set()
  const admitted = {}
  const flash = new Set()
  const ambulances = []
  let casualties = 0
  const applied = []

  for (const e of events) {
    const p = e.payload || {}

    // Ambulances animate from dispatch tick to etaTick, even while eta > cursor.
    if (e.type === 'DISPATCH' && e.tick <= cursor) {
      const eta = Number(p.etaTick)
      const from = hospitalCoords[p.hospitalId]
      const to = buildingCoords[p.buildingId]
      if (from && to && cursor <= eta) {
        const span = Math.max(1e-6, eta - e.tick)
        const f = Math.min(1, Math.max(0, (cursor - e.tick) / span))
        ambulances.push({
          lon: from[0] + (to[0] - from[0]) * f,
          lat: from[1] + (to[1] - from[1]) * f,
        })
      }
    }

    if (e.tick > cursor) continue
    applied.push(e)
    switch (e.type) {
      case 'DAMAGE': {
        const i = DMG_ORDER[p.damageState] ?? 0
        if (i > (worstDmg[p.buildingId] ?? -1)) worstDmg[p.buildingId] = i
        break
      }
      case 'ROAD_BLOCKED':
      case 'BRIDGE_FAILED':
        if (p.edgeId != null) blocked.add(p.edgeId)
        break
      case 'ADMITTED':
        admitted[p.hospitalId] = (admitted[p.hospitalId] || 0) + 1
        break
      case 'DECEASED':
        casualties += 1
        break
      case 'HOSPITAL_FULL':
        if (Math.floor(cursor) === e.tick) flash.add(p.hospitalId) // brief flash on its tick
        break
      default:
        break
    }
  }

  const admittedTotal = Object.values(admitted).reduce((a, b) => a + b, 0)
  return {
    worstDmg,
    blocked,
    admitted,
    admittedTotal,
    flash,
    ambulances,
    casualties,
    blockedCount: blocked.size,
    feed: applied.slice(-14).reverse(),
  }
}

function App() {
  const mapContainer = useRef(null)
  const mapRef = useRef(null)
  const cityRef = useRef(null) // enriched base FeatureCollections
  const hospCoordRef = useRef({})
  const bldgCoordRef = useRef({})
  const capacityRef = useRef({})
  const hospMarkersRef = useRef(new Map())
  const epiMarkerRef = useRef(null)

  const [ready, setReady] = useState(false)
  const [epicenter, setEpicenter] = useState(MONASTIR)
  const [magnitude, setMagnitude] = useState(6.8)
  const [depthKm, setDepthKm] = useState(10)
  const [seed, setSeed] = useState(42)
  const [horizonMinutes, setHorizonMinutes] = useState(120)

  const [events, setEvents] = useState([])
  const [horizon, setHorizon] = useState(0)
  const [cursor, setCursor] = useState(0)
  const [playing, setPlaying] = useState(false)
  const [speed, setSpeed] = useState(SPEEDS[1].v)
  const [loading, setLoading] = useState(false)
  const [error, setError] = useState(null)
  const [runId, setRunId] = useState(null)

  const derived = useMemo(
    () => derive(events, cursor, hospCoordRef.current, bldgCoordRef.current),
    [events, cursor],
  )

  // ---- Map init (once) ----
  useEffect(() => {
    const map = new maplibregl.Map({
      container: mapContainer.current,
      style: 'https://basemaps.cartocdn.com/gl/dark-matter-gl-style/style.json',
      center: MONASTIR,
      zoom: 13,
      pitch: 45,
      bearing: -20,
      antialias: true,
    })
    mapRef.current = map
    map.addControl(new maplibregl.NavigationControl({ visualizePitch: true }), 'top-right')
    map.on('click', (e) => setEpicenter([e.lngLat.lng, e.lngLat.lat]))

    map.on('load', async () => {
      let city
      try {
        city = await (await fetch('/api/city')).json()
      } catch (err) {
        console.error('/api/city failed', err)
        setError('Failed to load city')
        return
      }

      // Enrich base data with the replay props so paint expressions always resolve.
      const buildings = {
        ...city.buildings,
        features: city.buildings.features.map((f) => ({
          ...f,
          properties: { ...f.properties, color: NEUTRAL_BUILDING, height3d: baseHeightOf(f.properties) },
        })),
      }
      const roads = {
        ...city.roads,
        features: city.roads.features.map((f) => ({
          ...f,
          properties: { ...f.properties, blocked: false },
        })),
      }
      const hospitals = {
        ...city.hospitals,
        features: city.hospitals.features.map((f) => ({
          ...f,
          properties: { ...f.properties, full: false },
        })),
      }
      cityRef.current = { buildings, roads, hospitals }

      for (const f of buildings.features) bldgCoordRef.current[f.properties.id] = representativePoint(f.geometry)
      for (const f of hospitals.features) {
        hospCoordRef.current[f.properties.id] = f.geometry.coordinates
        capacityRef.current[f.properties.id] = f.properties.beds
      }

      map.addSource('roads', { type: 'geojson', data: roads })
      map.addSource('buildings', { type: 'geojson', data: buildings })
      map.addSource('hospitals', { type: 'geojson', data: hospitals })
      map.addSource('ambulances', { type: 'geojson', data: emptyFC() })

      map.addLayer({
        id: 'roads',
        type: 'line',
        source: 'roads',
        layout: { 'line-cap': 'round', 'line-join': 'round' },
        paint: {
          'line-color': ['case', ['get', 'isBridge'], '#8a94a6', '#3f4652'],
          'line-width': ['case', ['get', 'isBridge'], 4, 1.4],
          'line-opacity': 0.9,
        },
      })
      map.addLayer({
        id: 'roads-blocked',
        type: 'line',
        source: 'roads',
        filter: ['==', ['get', 'blocked'], true],
        layout: { 'line-cap': 'butt', 'line-join': 'round' },
        paint: {
          'line-color': '#ff3b3b',
          'line-width': 4,
          'line-dasharray': [1.5, 1.1],
          'line-blur': 0.6,
          'line-opacity': 0.95,
        },
      })
      // 3D extruded, damage-colored buildings (color + height3d are set per cursor in the
      // replay effect below — data-driven so buildings recolor / collapse as the scrub moves).
      map.addLayer({
        id: 'buildings',
        type: 'fill-extrusion',
        source: 'buildings',
        paint: {
          'fill-extrusion-color': ['get', 'color'],
          'fill-extrusion-height': ['get', 'height3d'],
          'fill-extrusion-base': 0,
          'fill-extrusion-opacity': 0.92,
          'fill-extrusion-vertical-gradient': true,
        },
      })
      map.addLayer({
        id: 'hospitals',
        type: 'circle',
        source: 'hospitals',
        paint: {
          'circle-radius': ['case', ['get', 'full'], 13, 9],
          'circle-color': ['case', ['get', 'full'], '#f59e0b', '#ff5a5a'],
          'circle-stroke-color': '#ffffff',
          'circle-stroke-width': 2,
          'circle-blur': 0.2,
          'circle-opacity': 0.95,
        },
      })
      map.addLayer({
        id: 'ambulances',
        type: 'circle',
        source: 'ambulances',
        paint: {
          'circle-radius': 6,
          'circle-color': '#fbbf24',
          'circle-stroke-color': '#fff7cd',
          'circle-stroke-width': 2,
          'circle-blur': 0.15,
        },
      })

      // Fit the whole town in view.
      const bounds = new maplibregl.LngLatBounds()
      for (const fc of [buildings, roads, hospitals]) {
        for (const f of fc.features) {
          const g = f.geometry
          if (g.type === 'Point') bounds.extend(g.coordinates)
          else if (g.type === 'LineString') g.coordinates.forEach((c) => bounds.extend(c))
          else if (g.type === 'Polygon') g.coordinates[0].forEach((c) => bounds.extend(c))
        }
      }
      // Dramatic tilted framing so the Monastir cluster fills the frame in 3D.
      if (!bounds.isEmpty()) {
        map.fitBounds(bounds, { padding: 30, bearing: -20, pitch: 55, maxZoom: 16.8, duration: 0 })
      }

      // Hospital admitted/capacity markers.
      for (const f of hospitals.features) {
        const el = document.createElement('div')
        el.className = 'hosp-count'
        el.textContent = `0/${f.properties.beds}`
        const marker = new maplibregl.Marker({ element: el, anchor: 'bottom', offset: [0, -13] })
          .setLngLat(f.geometry.coordinates)
          .addTo(map)
        hospMarkersRef.current.set(f.properties.id, { marker, el })
      }

      // Epicenter marker (draggable via map click).
      const epi = document.createElement('div')
      epi.className = 'epicenter'
      epiMarkerRef.current = new maplibregl.Marker({ element: epi })
        .setLngLat(MONASTIR)
        .addTo(map)

      // Popups.
      const rows = (obj, keys) =>
        keys.map(([k, label]) => `<div><b>${label}:</b> ${obj[k]}</div>`).join('')
      map.on('click', 'buildings', (e) => {
        const p = e.features[0].properties
        new maplibregl.Popup()
          .setLngLat(e.lngLat)
          .setHTML(
            `<strong>Building ${p.id}</strong>` +
              rows(p, [['type', 'Type'], ['yearBuilt', 'Year built'], ['floors', 'Floors'], ['population', 'Population'], ['heightMeters', 'Height (m)']]),
          )
          .addTo(map)
      })
      map.on('click', 'hospitals', (e) => {
        const p = e.features[0].properties
        new maplibregl.Popup()
          .setLngLat(e.lngLat)
          .setHTML(`<strong>Hospital ${p.id}</strong>` + rows(p, [['beds', 'Beds'], ['icuBeds', 'ICU beds']]))
          .addTo(map)
      })
      for (const layer of ['buildings', 'hospitals']) {
        map.on('mouseenter', layer, () => (map.getCanvas().style.cursor = 'pointer'))
        map.on('mouseleave', layer, () => (map.getCanvas().style.cursor = ''))
      }

      setReady(true)
    })

    return () => map.remove()
  }, [])

  // ---- Keep the epicenter marker in sync ----
  useEffect(() => {
    if (epiMarkerRef.current) epiMarkerRef.current.setLngLat(epicenter)
  }, [epicenter])

  // ---- Apply derived state to the map on every cursor/events change ----
  useEffect(() => {
    const map = mapRef.current
    const city = cityRef.current
    if (!ready || !map || !city) return

    map.getSource('buildings').setData({
      ...city.buildings,
      features: city.buildings.features.map((f) => {
        const raw = derived.worstDmg[f.properties.id] // undefined => pre-quake (no DAMAGE yet)
        const color = raw === undefined ? NEUTRAL_BUILDING : DMG3D_COLORS[raw]
        const base = baseHeightOf(f.properties)
        const height3d = raw === 4 ? base * 0.3 : base // collapsed reads as rubble
        return { ...f, properties: { ...f.properties, color, height3d } }
      }),
    })
    map.getSource('roads').setData({
      ...city.roads,
      features: city.roads.features.map((f) => ({
        ...f,
        properties: { ...f.properties, blocked: derived.blocked.has(f.properties.id) },
      })),
    })
    map.getSource('hospitals').setData({
      ...city.hospitals,
      features: city.hospitals.features.map((f) => ({
        ...f,
        properties: { ...f.properties, full: derived.flash.has(f.properties.id) },
      })),
    })
    map.getSource('ambulances').setData({
      type: 'FeatureCollection',
      features: derived.ambulances.map((a) => ({
        type: 'Feature',
        geometry: { type: 'Point', coordinates: [a.lon, a.lat] },
        properties: {},
      })),
    })

    for (const [id, { el }] of hospMarkersRef.current) {
      el.textContent = `${derived.admitted[id] || 0}/${capacityRef.current[id] ?? 0}`
      el.classList.toggle('full', derived.flash.has(id))
    }
  }, [derived, ready])

  // ---- Playback loop ----
  useEffect(() => {
    if (!playing) return
    let raf
    let last = null
    const step = (ts) => {
      if (last == null) last = ts
      const dt = (ts - last) / 1000
      last = ts
      setCursor((c) => {
        const n = c + dt * speed
        if (n >= horizon) {
          setPlaying(false)
          return horizon
        }
        return n
      })
      raf = requestAnimationFrame(step)
    }
    raf = requestAnimationFrame(step)
    return () => cancelAnimationFrame(raf)
  }, [playing, speed, horizon])

  async function simulate() {
    setLoading(true)
    setError(null)
    setPlaying(false)
    try {
      const res = await fetch('/api/simulate', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          epicenter: { lon: epicenter[0], lat: epicenter[1] },
          magnitude: Number(magnitude),
          depthKm: Number(depthKm),
          seed: Number(seed),
          horizonMinutes: Number(horizonMinutes),
        }),
      })
      if (!res.ok) throw new Error(`simulate failed: HTTP ${res.status}`)
      const data = await res.json()
      const evs = data.events || []
      setEvents(evs)
      setHorizon(evs.reduce((m, e) => Math.max(m, e.tick), 0))
      setCursor(0)
      setRunId(data.runId)
    } catch (err) {
      console.error(err)
      setError(String(err.message || err))
    } finally {
      setLoading(false)
    }
  }

  function togglePlay() {
    if (!events.length) return
    if (!playing && cursor >= horizon) setCursor(0)
    setPlaying((p) => !p)
  }

  const hasRun = events.length > 0

  return (
    <>
      <div ref={mapContainer} style={{ position: 'absolute', inset: 0 }} />

      {/* Control panel */}
      <div className="panel controls">
        <div className="panel-title">SeismoTwin — Quake Simulator</div>
        <label className="field">
          <span>Magnitude <b>{Number(magnitude).toFixed(1)}</b></span>
          <input type="range" min="4" max="8" step="0.1" value={magnitude}
            onChange={(e) => setMagnitude(e.target.value)} />
        </label>
        <div className="row">
          <label className="field small">
            <span>Depth (km)</span>
            <input type="number" min="1" step="1" value={depthKm}
              onChange={(e) => setDepthKm(e.target.value)} />
          </label>
          <label className="field small">
            <span>Seed</span>
            <input type="number" step="1" value={seed}
              onChange={(e) => setSeed(e.target.value)} />
          </label>
          <label className="field small">
            <span>Horizon</span>
            <input type="number" min="1" step="10" value={horizonMinutes}
              onChange={(e) => setHorizonMinutes(e.target.value)} />
          </label>
        </div>
        <div className="hint">Epicenter: {epicenter[1].toFixed(4)}, {epicenter[0].toFixed(4)} — click the map to move it</div>
        <button className="sim-btn" onClick={simulate} disabled={loading}>
          {loading ? 'Simulating…' : '⚡ Simulate'}
        </button>
        {error && <div className="error">{error}</div>}
        {runId && <div className="runid">run {runId.slice(0, 8)}…</div>}
      </div>

      {/* Counters + live event feed */}
      <div className="panel stats">
        <div className="counters">
          <Counter label="Tick" value={`${Math.floor(cursor)}/${horizon}`} />
          <Counter label="Casualties" value={derived.casualties} tone="bad" />
          <Counter label="Blocked roads" value={derived.blockedCount} tone="warn" />
          <Counter label="Admitted" value={derived.admittedTotal} tone="good" />
        </div>
        <div className="feed">
          {derived.feed.length === 0 && <div className="feed-empty">No events yet — run a simulation.</div>}
          {derived.feed.map((e, i) => (
            <div className={`ev ev-${e.type}`} key={i}>
              <span className="ev-t">t{e.tick}</span>
              <span className="ev-type">{e.type}</span>
              <span className="ev-d">{eventDetail(e)}</span>
            </div>
          ))}
        </div>
      </div>

      {/* Timeline scrubber */}
      <div className="panel scrubber">
        <button className="play" onClick={togglePlay} disabled={!hasRun}>
          {playing ? '❚❚' : '▶'}
        </button>
        <input className="scrub" type="range" min="0" max={horizon || 1} step="0.01"
          value={cursor} disabled={!hasRun}
          onChange={(e) => { setPlaying(false); setCursor(Number(e.target.value)) }} />
        <div className="tickread">t {Math.floor(cursor)} / {horizon}</div>
        <div className="speeds">
          {SPEEDS.map((s) => (
            <button key={s.v} className={speed === s.v ? 'sp active' : 'sp'}
              onClick={() => setSpeed(s.v)}>{s.label}</button>
          ))}
        </div>
      </div>

      <Legend />
    </>
  )
}

function Counter({ label, value, tone }) {
  return (
    <div className={`counter-box ${tone || ''}`}>
      <div className="cv">{value}</div>
      <div className="cl">{label}</div>
    </div>
  )
}

function eventDetail(e) {
  const p = e.payload || {}
  if (p.buildingId && p.hospitalId) return `${p.buildingId}→${p.hospitalId}`
  if (p.damageState) return `${p.buildingId} ${p.damageState}`
  return p.buildingId || p.edgeId || p.hospitalId || ''
}

function emptyFC() {
  return { type: 'FeatureCollection', features: [] }
}

// Extrusion height for a building: real heightMeters, else floors*3, else a sensible default.
function baseHeightOf(props) {
  if (props.heightMeters != null && props.heightMeters > 0) return props.heightMeters
  if (props.floors != null && props.floors > 0) return props.floors * 3
  return DEFAULT_HEIGHT_M
}

// A single [lon,lat] anchor for a feature (polygon centroid-ish / point as-is) — used as
// the ambulance destination for a building footprint.
function representativePoint(geom) {
  if (geom.type === 'Polygon') {
    const ring = geom.coordinates[0]
    let sx = 0
    let sy = 0
    let n = 0
    for (let i = 0; i < ring.length - 1; i++) {
      sx += ring[i][0]
      sy += ring[i][1]
      n += 1
    }
    return n ? [sx / n, sy / n] : ring[0]
  }
  return geom.coordinates
}

function Legend() {
  const swatch = (color, border) => ({
    display: 'inline-block',
    width: 14,
    height: 14,
    borderRadius: '50%',
    background: color,
    border: border || '1px solid #fff',
    marginRight: 8,
    verticalAlign: 'middle',
  })
  const row = { display: 'flex', alignItems: 'center', margin: '3px 0' }
  return (
    <div className="panel legend">
      <div style={{ fontWeight: 600, marginBottom: 6 }}>Damage</div>
      {[['Pre-quake', NEUTRAL_BUILDING], ['Safe', DMG3D_COLORS[0]], ['Minor', DMG3D_COLORS[1]], ['Moderate', DMG3D_COLORS[2]], ['Major', DMG3D_COLORS[3]], ['Collapsed', DMG3D_COLORS[4]]].map(([t, c]) => (
        <div key={t} style={row}><span style={swatch(c)} />{t}</div>
      ))}
      <div style={row}><span style={swatch('#ff5a5a', '2px solid #fff')} />Hospital</div>
      <div style={row}><span style={swatch('#fbbf24', '2px solid #fff7cd')} />Ambulance</div>
      <div style={row}><span style={{ ...swatch('#ff3b3b'), borderRadius: 2, height: 4 }} />Blocked road</div>
    </div>
  )
}

export default App
