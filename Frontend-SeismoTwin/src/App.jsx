import { memo, useEffect, useMemo, useRef, useState } from 'react'
import maplibregl from 'maplibre-gl'
import 'maplibre-gl/dist/maplibre-gl.css'
import {
  CartesianGrid, Legend as RLegend, Line, LineChart, ReferenceLine,
  ResponsiveContainer, Tooltip, XAxis, YAxis,
} from 'recharts'
import './App.css'

const MONASTIR = [10.8113, 35.7643]

// Damage-state ordering used by the replay — part of the derive() contract, do not change.
const DMG_ORDER = { SAFE: 0, MINOR: 1, MODERATE: 2, MAJOR: 3, COLLAPSED: 4 }

// 3D building palette on the dark ops theme. Pre-quake (no DAMAGE event applied yet) = neutral
// slate so the city reads as a city; then a SAFE→COLLAPSED ramp keyed on worst-damage-so-far.
const NEUTRAL_BUILDING = '#39414f'
const DMG3D_COLORS = { 0: '#2c9c8f', 1: '#eab308', 2: '#f97316', 3: '#ef4444', 4: '#0b0e16' }
const DMG_LABELS = ['Safe', 'Minor', 'Moderate', 'Major', 'Collapsed'] // index == DMG level
const DEFAULT_HEIGHT_M = 9
const FIRE_COLOR = '#ff5a1f' // red-hot tint that overrides the damage color while burning

// Cinematic layers (Task 11f) — all additive; do not affect the derive() replay contract.
const SHOCK_TICKS = 5 // shockwave ring expands/fades across the first few ticks from t0
const TILT = { bearing: -20, pitch: 55 } // shared 3D framing angle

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
  const burning = new Set()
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
      case 'FIRE_STARTED': // burning until a later FIRE_EXTINGUISHED (both gated by tick<=cursor)
        burning.add(p.buildingId)
        break
      case 'FIRE_EXTINGUISHED':
        burning.delete(p.buildingId)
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
    burning,
    ambulances,
    casualties,
    blockedCount: blocked.size,
    burningCount: burning.size,
    feed: applied.slice(-14).reverse(),
  }
}

// ---- Dashboard panels: pure functions of (events, cursor), same recompute pattern as derive() ----
// Computed at integer-tick granularity (all these events fire on integer ticks) so panels update
// once per tick rather than every animation frame.
function computeDashboard(events, cursor, hospIds) {
  const worst = {} // buildingId -> worst damage level so far
  const admitted = {} // hospitalId -> admitted count
  const alerts = []
  const alert = (e, kind, text) => alerts.push({ tick: e.tick, kind, text })

  for (const e of events) {
    if (e.tick > cursor) continue
    const p = e.payload || {}
    if (e.type === 'DAMAGE') {
      const i = DMG_ORDER[p.damageState] ?? 0
      if (i > (worst[p.buildingId] ?? -1)) worst[p.buildingId] = i
      if (p.damageState === 'COLLAPSED') alert(e, 'collapse', `Building collapsed — ${p.buildingId}`)
    } else if (e.type === 'ADMITTED') {
      admitted[p.hospitalId] = (admitted[p.hospitalId] || 0) + 1
    } else if (e.type === 'BRIDGE_FAILED') {
      alert(e, 'bridge', `Bridge failed — ${p.edgeId}`)
    } else if (e.type === 'HOSPITAL_FULL') {
      alert(e, 'hospital', `Hospital full — ${p.hospitalId}`)
    } else if (e.type === 'FIRE_STARTED' && p.cause === 'SPREAD') {
      alert(e, 'fire', `Fire spreading — ${p.buildingId}`)
    } else if (e.type === 'DECEASED') {
      alert(e, 'death', `Casualty reported${p.buildingId ? ` — ${p.buildingId}` : ''}`)
    }
  }

  const counts = [0, 0, 0, 0, 0]
  for (const v of Object.values(worst)) counts[v] += 1
  const total = Object.keys(worst).length
  const rows = hospIds.map((h) => {
    const occ = admitted[h.id] || 0
    const ratio = h.beds ? occ / h.beds : 0
    const status = ratio >= 1 ? 'Full' : ratio >= 0.7 ? 'High' : 'Normal'
    return { id: h.id, occ, beds: h.beds, ratio, status }
  })
  return { counts, total, rows, alerts: alerts.slice(-40).reverse() }
}

// Cumulative time-series across every tick (computed once per run, not per cursor). Admitted /
// blocked / deceased are cumulative; fires is the active count (start +1, extinguish -1).
function computeSeries(events, horizon) {
  const admD = new Array(horizon + 1).fill(0)
  const blkD = new Array(horizon + 1).fill(0)
  const decD = new Array(horizon + 1).fill(0)
  const fireD = new Array(horizon + 1).fill(0)
  for (const e of events) {
    const t = e.tick
    if (t < 0 || t > horizon) continue
    if (e.type === 'ADMITTED') admD[t] += 1
    else if (e.type === 'ROAD_BLOCKED' || e.type === 'BRIDGE_FAILED') blkD[t] += 1
    else if (e.type === 'DECEASED') decD[t] += 1
    else if (e.type === 'FIRE_STARTED') fireD[t] += 1
    else if (e.type === 'FIRE_EXTINGUISHED') fireD[t] -= 1
  }
  const data = []
  let adm = 0
  let blk = 0
  let dec = 0
  let fire = 0
  for (let t = 0; t <= horizon; t += 1) {
    adm += admD[t]
    blk += blkD[t]
    dec += decD[t]
    fire += fireD[t]
    data.push({ tick: t, admitted: adm, blocked: blk, deceased: dec, fires: fire })
  }
  return data
}

function App() {
  const mapContainer = useRef(null)
  const mapRef = useRef(null)
  const cityRef = useRef(null) // enriched base FeatureCollections
  const hospCoordRef = useRef({})
  const bldgCoordRef = useRef({})
  const capacityRef = useRef({})
  const hospMarkersRef = useRef(new Map())
  const hospIdsRef = useRef([]) // [{id, beds}] for the hospital status table
  const fireMarkersRef = useRef(new Map()) // buildingId -> {marker, el}; created lazily, toggled
  const epiMarkerRef = useRef(null)
  const shockMarkerRef = useRef(null)
  const shockRingRef = useRef(null)
  const simEpicenterRef = useRef(MONASTIR)

  const [ready, setReady] = useState(false)
  const [showHeatmap, setShowHeatmap] = useState(true)
  const [dashOpen, setDashOpen] = useState(true)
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

  // Dashboard panels update at integer-tick granularity; the time-series is per-run.
  const floorCursor = Math.floor(cursor)
  const dashboard = useMemo(
    () => computeDashboard(events, floorCursor, hospIdsRef.current),
    [events, floorCursor],
  )
  const series = useMemo(() => computeSeries(events, horizon), [events, horizon])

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
    map.addControl(new maplibregl.NavigationControl({ visualizePitch: true }), 'bottom-right')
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
      hospIdsRef.current = hospitals.features.map((f) => ({ id: f.properties.id, beds: f.properties.beds }))

      map.addSource('roads', { type: 'geojson', data: roads })
      map.addSource('buildings', { type: 'geojson', data: buildings })
      map.addSource('hospitals', { type: 'geojson', data: hospitals })
      map.addSource('ambulances', { type: 'geojson', data: emptyFC() })
      map.addSource('shaking', { type: 'geojson', data: emptyFC() })

      // MMI ground-shaking heatmap — added first so it sits UNDER roads/buildings/markers but
      // over the basemap. Weighted by per-building SHAKING intensity (populated on simulate).
      map.addLayer({
        id: 'shaking-heat',
        type: 'heatmap',
        source: 'shaking',
        paint: {
          'heatmap-weight': ['interpolate', ['linear'], ['get', 'intensity'], 0, 0, 12, 1],
          'heatmap-intensity': ['interpolate', ['linear'], ['zoom'], 10, 1, 16, 3],
          'heatmap-radius': ['interpolate', ['linear'], ['zoom'], 10, 14, 16, 46],
          'heatmap-opacity': 0.55,
          'heatmap-color': [
            'interpolate', ['linear'], ['heatmap-density'],
            0, 'rgba(0,0,0,0)',
            0.1, '#2c7bb6',
            0.3, '#00a884',
            0.5, '#f7f733',
            0.7, '#fdae61',
            0.9, '#e34a33',
            1, '#8b0000',
          ],
        },
      })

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

      // Dramatic tilted framing so the whole Monastir cluster fills the frame in 3D (pre-sim).
      const bounds = computeCityBounds(cityRef.current)
      if (!bounds.isEmpty()) {
        map.fitBounds(bounds, { padding: 30, ...TILT, maxZoom: 16.8, duration: 0 })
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

      // Epicenter marker (follows the click/last-simulate coord).
      const epi = document.createElement('div')
      epi.className = 'epicenter'
      epiMarkerRef.current = new maplibregl.Marker({ element: epi })
        .setLngLat(MONASTIR)
        .addTo(map)

      // Expanding shockwave ring — a 0×0 wrapper (positioned by MapLibre) holds a ring whose
      // scale/opacity we drive from the cursor across the first few ticks (see effect below).
      const shockWrap = document.createElement('div')
      const shockRing = document.createElement('div')
      shockRing.className = 'shockwave'
      shockWrap.appendChild(shockRing)
      shockMarkerRef.current = new maplibregl.Marker({ element: shockWrap }).setLngLat(MONASTIR).addTo(map)
      shockRingRef.current = shockRing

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

  // ---- Toggle the MMI heatmap layer ----
  useEffect(() => {
    const map = mapRef.current
    if (!ready || !map || !map.getLayer('shaking-heat')) return
    map.setLayoutProperty('shaking-heat', 'visibility', showHeatmap ? 'visible' : 'none')
  }, [showHeatmap, ready])

  // ---- Cursor-driven shockwave: expands + fades across the first SHOCK_TICKS ticks, so it
  //      re-triggers whenever the user scrubs back to t0 and plays forward. ----
  useEffect(() => {
    const ring = shockRingRef.current
    if (!ring) return
    if (events.length > 0 && cursor <= SHOCK_TICKS) {
      const p = Math.max(0, cursor) / SHOCK_TICKS
      ring.style.transform = `translate(-50%,-50%) scale(${0.3 + p * 11})`
      ring.style.opacity = String(0.75 * (1 - p))
    } else {
      ring.style.opacity = '0'
    }
  }, [cursor, events, ready])

  // Tilted framing helpers (Task 11f). Full-city view is reused by the reset control.
  function frameCity() {
    const map = mapRef.current
    const city = cityRef.current
    if (!map || !city) return
    const b = computeCityBounds(city)
    if (!b.isEmpty()) map.fitBounds(b, { padding: 30, ...TILT, maxZoom: 16.8, duration: 900 })
  }

  // After a sim, tighten onto the epicenter + damaged buildings so the action fills the frame.
  function frameAffected(evs, epi) {
    const map = mapRef.current
    if (!map) return
    const b = new maplibregl.LngLatBounds()
    b.extend(epi)
    let n = 0
    for (const e of evs) {
      const p = e.payload || {}
      if (e.type === 'DAMAGE' && p.damageState && p.damageState !== 'SAFE') {
        const c = bldgCoordRef.current[p.buildingId]
        if (c) {
          b.extend(c)
          n += 1
        }
      }
    }
    if (n === 0) {
      const d = 0.006 // ~650 m fallback box around the epicenter
      b.extend([epi[0] - d, epi[1] - d])
      b.extend([epi[0] + d, epi[1] + d])
    }
    map.fitBounds(b, { padding: 90, ...TILT, maxZoom: 17, duration: 1100 })
  }

  // ---- Apply derived state to the map on every cursor/events change ----
  useEffect(() => {
    const map = mapRef.current
    const city = cityRef.current
    if (!ready || !map || !city) return

    map.getSource('buildings').setData({
      ...city.buildings,
      features: city.buildings.features.map((f) => {
        const id = f.properties.id
        const raw = derived.worstDmg[id] // undefined => pre-quake (no DAMAGE yet)
        // Active fire tints the building red-hot, overriding the damage color; reverts on burnout.
        const color = derived.burning.has(id)
          ? FIRE_COLOR
          : raw === undefined ? NEUTRAL_BUILDING : DMG3D_COLORS[raw]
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

    // Animated fire markers above burning buildings: hide all, then show the currently-burning
    // set (markers created lazily and kept, so scrubbing back/forward just toggles visibility).
    for (const { el } of fireMarkersRef.current.values()) el.style.display = 'none'
    for (const id of derived.burning) {
      let m = fireMarkersRef.current.get(id)
      if (!m) {
        const c = bldgCoordRef.current[id]
        if (!c) continue
        const el = document.createElement('div')
        el.className = 'fire'
        const marker = new maplibregl.Marker({ element: el, anchor: 'bottom', offset: [0, -4] })
          .setLngLat(c)
          .addTo(map)
        m = { marker, el }
        fireMarkersRef.current.set(id, m)
      }
      m.el.style.display = 'block'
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

      const map = mapRef.current
      const epi = [epicenter[0], epicenter[1]]
      simEpicenterRef.current = epi
      if (shockMarkerRef.current) shockMarkerRef.current.setLngLat(epi)
      if (map && map.getSource('shaking')) {
        // MMI heatmap points: per-building SHAKING intensity at the building's centroid.
        const feats = []
        for (const e of evs) {
          if (e.type !== 'SHAKING') continue
          const c = bldgCoordRef.current[e.payload.buildingId]
          if (c) {
            feats.push({
              type: 'Feature',
              geometry: { type: 'Point', coordinates: c },
              properties: { intensity: Number(e.payload.intensity) || 0 },
            })
          }
        }
        map.getSource('shaking').setData({ type: 'FeatureCollection', features: feats })
      }
      frameAffected(evs, epi) // tighten the camera onto the affected area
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
        <div className="row">
          <button className="sim-btn" onClick={simulate} disabled={loading}>
            {loading ? 'Simulating…' : '⚡ Simulate'}
          </button>
          <button className="ghost-btn" onClick={frameCity} disabled={!ready} title="Zoom out to the whole city">
            ⤢ Reset view
          </button>
        </div>
        {error && <div className="error">{error}</div>}
        {runId && <div className="runid">run {runId.slice(0, 8)}…</div>}
      </div>

      {/* Command dashboard rail (collapsible) — kept narrow so the map stays the hero. */}
      {dashOpen ? (
        <div className="panel dashboard-rail">
          <div className="rail-head">
            <span>Command Dashboard</span>
            <button className="rail-collapse" onClick={() => setDashOpen(false)} title="Collapse dashboard">✕</button>
          </div>

          <div className="counters">
            <Counter label="Tick" value={`${Math.floor(cursor)}/${horizon}`} />
            <Counter label="Casualties" value={derived.casualties} tone="bad" />
            <Counter label="Fires" value={derived.burningCount} tone="fire" />
            <Counter label="Blocked roads" value={derived.blockedCount} tone="warn" />
            <Counter label="Admitted" value={derived.admittedTotal} tone="good" />
          </div>

          <div className="card">
            <div className="card-title">Damage distribution</div>
            <DamageDonut counts={dashboard.counts} total={dashboard.total} />
          </div>

          <div className="card">
            <div className="card-title">Hospital status</div>
            <HospitalTable rows={dashboard.rows} />
          </div>

          <div className="card">
            <div className="card-title">Casualties & capacity over time</div>
            <CapacityGraph data={series} cursorTick={floorCursor} horizon={horizon} />
          </div>

          <div className="card">
            <div className="card-title">Live alerts</div>
            <AlertsFeed alerts={dashboard.alerts} />
          </div>
        </div>
      ) : (
        <button className="panel dash-reopen" onClick={() => setDashOpen(true)}>▤ Dashboard</button>
      )}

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

      <Legend showHeatmap={showHeatmap} onToggleHeatmap={() => setShowHeatmap((v) => !v)} />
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

// SVG donut of building counts by worst damage state at the cursor (uses the damage palette).
function DamageDonut({ counts, total }) {
  const R = 46
  const SW = 16
  const C = 2 * Math.PI * R
  let acc = 0
  const segs = counts.map((v, i) => {
    const frac = total ? v / total : 0
    const seg = { i, v, frac, len: frac * C, off: acc }
    acc += frac * C
    return seg
  }).filter((s) => s.len > 0)
  return (
    <div className="donut-wrap">
      <svg className="donut" viewBox="0 0 120 120" width="120" height="120">
        <circle cx="60" cy="60" r={R} fill="none" stroke="#20242e" strokeWidth={SW} />
        {segs.map((s) => (
          <circle key={s.i} cx="60" cy="60" r={R} fill="none"
            stroke={DMG3D_COLORS[s.i]} strokeWidth={SW}
            strokeDasharray={`${s.len} ${C - s.len}`} strokeDashoffset={-s.off}
            transform="rotate(-90 60 60)" strokeLinecap="butt" />
        ))}
        <text x="60" y="55" className="donut-total">{total}</text>
        <text x="60" y="72" className="donut-sub">buildings</text>
      </svg>
      <div className="donut-legend">
        {counts.map((v, i) => (
          <div className="dl-row" key={i}>
            <span className="dl-sw" style={{ background: DMG3D_COLORS[i] }} />
            <span className="dl-name">{DMG_LABELS[i]}</span>
            <span className="dl-num">{v}</span>
            <span className="dl-pct">{total ? Math.round((v / total) * 100) : 0}%</span>
          </div>
        ))}
      </div>
    </div>
  )
}

function HospitalTable({ rows }) {
  if (rows.length === 0) return <div className="feed-empty">No hospitals.</div>
  return (
    <table className="hosp-table">
      <thead>
        <tr><th>Hospital</th><th>Occupancy</th><th>Status</th></tr>
      </thead>
      <tbody>
        {rows.map((r) => (
          <tr key={r.id}>
            <td>{r.id}</td>
            <td className="num">{r.occ}/{r.beds}</td>
            <td><span className={`badge badge-${r.status.toLowerCase()}`}>{r.status}</span></td>
          </tr>
        ))}
      </tbody>
    </table>
  )
}

// Recharts line graph; memoized so it only re-renders when the series or the integer cursor
// tick changes (not on every playback frame).
const CapacityGraph = memo(function CapacityGraph({ data, cursorTick, horizon }) {
  if (data.length === 0) return <div className="feed-empty">Run a simulation to plot metrics.</div>
  return (
    <ResponsiveContainer width="100%" height={150}>
      <LineChart data={data} margin={{ top: 6, right: 8, bottom: 0, left: -18 }}>
        <CartesianGrid stroke="#252a35" strokeDasharray="3 3" />
        <XAxis dataKey="tick" stroke="#7f8798" tick={{ fontSize: 10 }} domain={[0, horizon]}
          type="number" tickCount={6} />
        <YAxis stroke="#7f8798" tick={{ fontSize: 10 }} allowDecimals={false} width={34} />
        <Tooltip contentStyle={{ background: '#11141c', border: '1px solid #2a2f3a', borderRadius: 8, fontSize: 12 }}
          labelStyle={{ color: '#cbd5e0' }} labelFormatter={(t) => `t ${t}`} />
        <RLegend wrapperStyle={{ fontSize: 10 }} />
        <ReferenceLine x={cursorTick} stroke="#f6ad55" strokeWidth={1.5} />
        <Line type="monotone" dataKey="admitted" name="Admitted" stroke="#68d391" dot={false} isAnimationActive={false} strokeWidth={1.6} />
        <Line type="monotone" dataKey="blocked" name="Blocked" stroke="#f6ad55" dot={false} isAnimationActive={false} strokeWidth={1.6} />
        <Line type="monotone" dataKey="fires" name="Active fires" stroke="#ff5a1f" dot={false} isAnimationActive={false} strokeWidth={1.6} />
        <Line type="monotone" dataKey="deceased" name="Deceased" stroke="#fc8181" dot={false} isAnimationActive={false} strokeWidth={1.6} />
      </LineChart>
    </ResponsiveContainer>
  )
})

function AlertsFeed({ alerts }) {
  if (alerts.length === 0) return <div className="feed-empty">No alerts yet — run a simulation.</div>
  return (
    <div className="alerts">
      {alerts.map((a, i) => (
        <div className={`alert alert-${a.kind}`} key={i}>
          <span className="alert-t">t{a.tick}</span>
          <span className="alert-text">{a.text}</span>
        </div>
      ))}
    </div>
  )
}

function emptyFC() {
  return { type: 'FeatureCollection', features: [] }
}

// Bounds covering every city feature (buildings/roads/hospitals) — the whole-city framing.
function computeCityBounds(city) {
  const b = new maplibregl.LngLatBounds()
  for (const fc of [city.buildings, city.roads, city.hospitals]) {
    for (const f of fc.features) {
      const g = f.geometry
      if (g.type === 'Point') b.extend(g.coordinates)
      else if (g.type === 'LineString') g.coordinates.forEach((c) => b.extend(c))
      else if (g.type === 'Polygon') g.coordinates[0].forEach((c) => b.extend(c))
    }
  }
  return b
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

function Legend({ showHeatmap, onToggleHeatmap }) {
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
      <div style={row}><span style={swatch(FIRE_COLOR, '2px solid #ffd28a')} />On fire</div>
      <div style={row}><span style={swatch('#ff5a5a', '2px solid #fff')} />Hospital</div>
      <div style={row}><span style={swatch('#fbbf24', '2px solid #fff7cd')} />Ambulance</div>
      <div style={row}><span style={{ ...swatch('#ff3b3b'), borderRadius: 2, height: 4 }} />Blocked road</div>
      <div style={row}><span style={swatch('rgba(246,173,85,0.35)', '2px solid #f6ad55')} />Epicenter</div>
      <label className="legend-toggle">
        <input type="checkbox" checked={showHeatmap} onChange={onToggleHeatmap} />
        <span>MMI heatmap</span>
        <span className="mmi-bar" />
      </label>
    </div>
  )
}

export default App
