import { memo, useCallback, useEffect, useMemo, useRef, useState } from 'react'
import maplibregl from 'maplibre-gl'
import 'maplibre-gl/dist/maplibre-gl.css'
import {
  CartesianGrid, Legend as RLegend, Line, LineChart, ReferenceLine,
  ResponsiveContainer, Tooltip, XAxis, YAxis,
} from 'recharts'
import './App.css'

const MONASTIR = [10.8113, 35.7643]

// Damage-state ordering used by the replay — part of the replay contract, do not change.
const DMG_ORDER = { SAFE: 0, MINOR: 1, MODERATE: 2, MAJOR: 3, COLLAPSED: 4 }

// 3D building palette on the dark ops theme. Pre-quake (no DAMAGE event applied yet) = neutral
// slate so the city reads as a city; then a SAFE→COLLAPSED ramp keyed on worst-damage-so-far.
const NEUTRAL_BUILDING = '#39414f'
const DMG3D_COLORS = { 0: '#2c9c8f', 1: '#eab308', 2: '#f97316', 3: '#ef4444', 4: '#0b0e16' }
const DMG_LABELS = ['Safe', 'Minor', 'Moderate', 'Major', 'Collapsed'] // index == DMG level
const DEFAULT_HEIGHT_M = 9
const FIRE_COLOR = '#ff5a1f' // red-hot tint that overrides the damage color while burning

// Cinematic layers (Task 11f) — all additive; do not affect the replay contract.
const SHOCK_TICKS = 5 // shockwave ring expands/fades across the first few ticks from t0
const TILT = { bearing: -20, pitch: 55 } // shared 3D framing angle

const SPEEDS = [
  { label: '1×', v: 4 },
  { label: '2×', v: 8 },
  { label: '4×', v: 16 },
  { label: '8×', v: 32 },
]

// Feature-state paint helpers: dmg = -1 (pre-quake) | 0..4, burning = bool. All replay colors
// are resolved in the GPU paint expressions, so per-cursor updates are setFeatureState diffs
// instead of GeoJSON rebuilds.
const DMG_STATE = ['coalesce', ['feature-state', 'dmg'], -1]
const BURNING_STATE = ['boolean', ['feature-state', 'burning'], false]
const FIRE_GLOW_R = 11
const FIRE_CORE_R = 4

// Dashboard panels re-render at most this often during playback (scrub/pause = immediate).
const DASH_INTERVAL_MS = 250

// ---- Replay cache: per-tick snapshots built ONCE per run (Task 15a) ----
// One forward pass over the event log; snapshot[t] is produced from snapshot[t-1] by applying
// only tick t's events. Structures are shared between ticks when unchanged (copy-on-write), so
// the cache stays compact and scrubbing to any tick — forward or backward — is an O(1) lookup.
// Semantics are identical to the old per-frame derive()/computeDashboard() rescans.
const EMPTY_SET = new Set()
const EMPTY_SNAP = {
  worstDmg: new Map(), counts: [0, 0, 0, 0, 0], dmgTotal: 0,
  blocked: new Set(), admitted: new Map(), admittedTotal: 0,
  burning: new Set(), dispatches: [], casualties: 0, flash: EMPTY_SET, alertsLen: 0,
}
const EMPTY_CACHE = { snaps: [EMPTY_SNAP], alerts: [], horizon: 0 }

function buildReplayCache(events, hospitalCoords, buildingCoords) {
  if (!events.length) return EMPTY_CACHE
  let horizon = 0
  for (const e of events) if (e.tick > horizon) horizon = e.tick
  // Bucket by tick (the engine log is tick-ordered; bucketing preserves intra-tick order).
  const byTick = new Array(horizon + 1)
  for (const e of events) {
    const t = e.tick
    if (t < 0 || t > horizon) continue
    if (byTick[t]) byTick[t].push(e)
    else byTick[t] = [e]
  }

  const alerts = [] // cumulative, tick-ordered; snapshots index into it via alertsLen
  const snaps = new Array(horizon + 1)
  let worstDmg = new Map() // buildingId -> worst damage level so far
  let counts = [0, 0, 0, 0, 0] // building count per damage level (mirrors worstDmg)
  let blocked = new Set()
  let admitted = new Map() // hospitalId -> admitted count
  let admittedTotal = 0
  let burning = new Set()
  let dispatches = [] // active ambulance runs: {tick, eta, from, to}
  let casualties = 0

  for (let t = 0; t <= horizon; t += 1) {
    let dmgCopied = false
    let blockedCopied = false
    let admittedCopied = false
    let burnCopied = false
    let dispCopied = false
    let flash = EMPTY_SET // HOSPITAL_FULL flashes only on its exact tick

    if (dispatches.length && dispatches.some((d) => d.eta < t)) {
      dispatches = dispatches.filter((d) => d.eta >= t)
      dispCopied = true
    }

    for (const e of byTick[t] || []) {
      const p = e.payload || {}
      switch (e.type) {
        case 'DAMAGE': {
          const i = DMG_ORDER[p.damageState] ?? 0
          const prev = worstDmg.get(p.buildingId)
          if (prev === undefined || i > prev) {
            if (!dmgCopied) {
              worstDmg = new Map(worstDmg)
              counts = counts.slice()
              dmgCopied = true
            }
            worstDmg.set(p.buildingId, i)
            if (prev !== undefined) counts[prev] -= 1
            counts[i] += 1
          }
          if (p.damageState === 'COLLAPSED') alerts.push({ tick: t, kind: 'collapse', text: `Building collapsed — ${p.buildingId}` })
          break
        }
        case 'ROAD_BLOCKED':
        case 'BRIDGE_FAILED':
          if (e.type === 'BRIDGE_FAILED') alerts.push({ tick: t, kind: 'bridge', text: `Bridge failed — ${p.edgeId}` })
          if (p.edgeId != null && !blocked.has(p.edgeId)) {
            if (!blockedCopied) {
              blocked = new Set(blocked)
              blockedCopied = true
            }
            blocked.add(p.edgeId)
          }
          break
        case 'ADMITTED':
          if (!admittedCopied) {
            admitted = new Map(admitted)
            admittedCopied = true
          }
          admitted.set(p.hospitalId, (admitted.get(p.hospitalId) || 0) + 1)
          admittedTotal += 1
          break
        case 'DECEASED':
          casualties += 1
          alerts.push({ tick: t, kind: 'death', text: `Casualty reported${p.buildingId ? ` — ${p.buildingId}` : ''}` })
          break
        case 'HOSPITAL_FULL':
          alerts.push({ tick: t, kind: 'hospital', text: `Hospital full — ${p.hospitalId}` })
          if (flash === EMPTY_SET) flash = new Set()
          flash.add(p.hospitalId)
          break
        case 'FIRE_STARTED':
          if (p.cause === 'SPREAD') alerts.push({ tick: t, kind: 'fire', text: `Fire spreading — ${p.buildingId}` })
          if (!burning.has(p.buildingId)) {
            if (!burnCopied) {
              burning = new Set(burning)
              burnCopied = true
            }
            burning.add(p.buildingId)
          }
          break
        case 'FIRE_EXTINGUISHED':
          if (burning.has(p.buildingId)) {
            if (!burnCopied) {
              burning = new Set(burning)
              burnCopied = true
            }
            burning.delete(p.buildingId)
          }
          break
        case 'DISPATCH': {
          const eta = Number(p.etaTick)
          const from = hospitalCoords[p.hospitalId]
          const to = buildingCoords[p.buildingId]
          if (from && to && Number.isFinite(eta) && eta >= t) {
            if (!dispCopied) {
              dispatches = dispatches.slice()
              dispCopied = true
            }
            dispatches.push({ tick: t, eta, from, to })
          }
          break
        }
        default:
          break
      }
    }

    snaps[t] = {
      worstDmg, counts, dmgTotal: worstDmg.size,
      blocked, admitted, admittedTotal,
      burning, dispatches, casualties, flash,
      alertsLen: alerts.length,
    }
  }
  return { snaps, alerts, horizon }
}

// O(1) per-frame derive: snapshot lookup + sub-tick ambulance interpolation between ticks.
function deriveFromCache(cache, cursor) {
  const t = Math.min(Math.max(Math.floor(cursor), 0), cache.horizon)
  const snap = cache.snaps[t]
  const ambulances = []
  for (const d of snap.dispatches) {
    if (cursor <= d.eta) { // d.tick <= t <= cursor always holds for active dispatches
      const span = Math.max(1e-6, d.eta - d.tick)
      const f = Math.min(1, Math.max(0, (cursor - d.tick) / span))
      ambulances.push({
        lon: d.from[0] + (d.to[0] - d.from[0]) * f,
        lat: d.from[1] + (d.to[1] - d.from[1]) * f,
      })
    }
  }
  return {
    snap,
    ambulances,
    admitted: snap.admitted,
    admittedTotal: snap.admittedTotal,
    casualties: snap.casualties,
    blockedCount: snap.blocked.size,
    burningCount: snap.burning.size,
  }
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
  const epiMarkerRef = useRef(null)
  const shockMarkerRef = useRef(null)
  const shockRingRef = useRef(null)
  const simEpicenterRef = useRef(MONASTIR)
  const lastPaintRef = useRef(null) // snapshot last applied to the map (for feature-state diffs)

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

  const cursorRef = useRef(0)
  cursorRef.current = cursor

  // Per-tick snapshot cache: rebuilt only when a new simulation loads.
  const cache = useMemo(
    () => buildReplayCache(events, hospCoordRef.current, bldgCoordRef.current),
    [events],
  )
  const derived = useMemo(() => deriveFromCache(cache, cursor), [cache, cursor])

  // Dashboard panels follow the cursor at integer-tick granularity, throttled during playback
  // (interval below); pause/scrub snaps them to the cursor immediately.
  const floorCursor = Math.floor(cursor)
  const [dashTick, setDashTick] = useState(0)
  useEffect(() => {
    if (!playing) setDashTick(floorCursor)
  }, [playing, floorCursor])
  useEffect(() => {
    if (!playing) return
    const id = setInterval(() => setDashTick(Math.floor(cursorRef.current)), DASH_INTERVAL_MS)
    return () => clearInterval(id)
  }, [playing])

  const dashboard = useMemo(() => {
    const snap = cache.snaps[Math.min(Math.max(dashTick, 0), cache.horizon)]
    const rows = hospIdsRef.current.map((h) => {
      const occ = snap.admitted.get(h.id) || 0
      const ratio = h.beds ? occ / h.beds : 0
      const status = ratio >= 1 ? 'Full' : ratio >= 0.7 ? 'High' : 'Normal'
      return { id: h.id, occ, beds: h.beds, ratio, status }
    })
    const start = Math.max(0, snap.alertsLen - 40)
    const alerts = cache.alerts.slice(start, snap.alertsLen).reverse()
    return { counts: snap.counts, total: snap.dmgTotal, rows, alerts }
  }, [cache, dashTick])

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

      // Enrich buildings with the base extrusion height; all replay-driven props (damage color,
      // fire tint, blocked, full) live in feature-state so per-cursor updates never rebuild data.
      const buildings = {
        ...city.buildings,
        features: city.buildings.features.map((f) => ({
          ...f,
          properties: { ...f.properties, height3d: baseHeightOf(f.properties) },
        })),
      }
      const roads = city.roads
      const hospitals = city.hospitals
      cityRef.current = { buildings, roads, hospitals }

      for (const f of buildings.features) bldgCoordRef.current[f.properties.id] = representativePoint(f.geometry)
      for (const f of hospitals.features) {
        hospCoordRef.current[f.properties.id] = f.geometry.coordinates
        capacityRef.current[f.properties.id] = f.properties.beds
      }
      hospIdsRef.current = hospitals.features.map((f) => ({ id: f.properties.id, beds: f.properties.beds }))

      map.addSource('roads', { type: 'geojson', data: roads, promoteId: 'id' })
      map.addSource('buildings', { type: 'geojson', data: buildings, promoteId: 'id' })
      map.addSource('hospitals', { type: 'geojson', data: hospitals, promoteId: 'id' })
      map.addSource('ambulances', { type: 'geojson', data: emptyFC() })
      map.addSource('shaking', { type: 'geojson', data: emptyFC() })
      // One anchor point per building for the data-driven fire layers (set once per city).
      map.addSource('fire-points', {
        type: 'geojson',
        promoteId: 'id',
        data: {
          type: 'FeatureCollection',
          features: buildings.features.map((f) => ({
            type: 'Feature',
            geometry: { type: 'Point', coordinates: bldgCoordRef.current[f.properties.id] },
            properties: { id: f.properties.id },
          })),
        },
      })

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
        layout: { 'line-cap': 'butt', 'line-join': 'round' },
        paint: {
          'line-color': '#ff3b3b',
          'line-width': 4,
          'line-dasharray': [1.5, 1.1],
          'line-blur': 0.6,
          'line-opacity': ['case', ['boolean', ['feature-state', 'blocked'], false], 0.95, 0],
        },
      })
      // 3D extruded, damage-colored buildings — color/height resolved from feature-state in the
      // paint expressions, so buildings recolor / collapse as the scrub moves without setData.
      map.addLayer({
        id: 'buildings',
        type: 'fill-extrusion',
        source: 'buildings',
        paint: {
          'fill-extrusion-color': ['case',
            BURNING_STATE, FIRE_COLOR, // active fire tints red-hot, reverts on burnout
            ['match', DMG_STATE,
              0, DMG3D_COLORS[0], 1, DMG3D_COLORS[1], 2, DMG3D_COLORS[2],
              3, DMG3D_COLORS[3], 4, DMG3D_COLORS[4],
              NEUTRAL_BUILDING]],
          'fill-extrusion-height': ['case',
            ['==', DMG_STATE, 4], ['*', ['get', 'height3d'], 0.3], // collapsed reads as rubble
            ['get', 'height3d']],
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
          'circle-radius': ['case', ['boolean', ['feature-state', 'full'], false], 13, 9],
          'circle-color': ['case', ['boolean', ['feature-state', 'full'], false], '#f59e0b', '#ff5a5a'],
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
      // Fire glow above burning buildings: a single data-driven glow+core circle pair toggled
      // per building via the "burning" feature-state (no per-fire DOM nodes, so thousands of
      // simultaneous fires stay two draw calls). A global rAF flickers the radii (effect below).
      map.addLayer({
        id: 'fires-glow',
        type: 'circle',
        source: 'fire-points',
        paint: {
          'circle-color': '#ff7a1a',
          'circle-radius': FIRE_GLOW_R,
          'circle-blur': 1,
          'circle-opacity': ['case', BURNING_STATE, 0.85, 0],
          'circle-pitch-alignment': 'viewport',
        },
      })
      map.addLayer({
        id: 'fires-core',
        type: 'circle',
        source: 'fire-points',
        paint: {
          'circle-color': '#ffd24d',
          'circle-radius': FIRE_CORE_R,
          'circle-blur': 0.5,
          'circle-opacity': ['case', BURNING_STATE, 0.95, 0],
          'circle-pitch-alignment': 'viewport',
        },
      })

      // Dramatic tilted framing so the whole city cluster fills the frame in 3D (pre-sim).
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

      lastPaintRef.current = null // fresh map has no feature-state; force a full re-apply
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

  // ---- Apply the current snapshot to the map: feature-state diffs vs the last applied
  //      snapshot. Shared structures make unchanged ticks reference-equal, so most frames only
  //      move the ambulances; a new run diffs cleanly against the old run's final state. ----
  useEffect(() => {
    const map = mapRef.current
    if (!ready || !map || !cityRef.current) return
    const snap = derived.snap
    const prev = lastPaintRef.current || EMPTY_SNAP
    if (snap !== prev) {
      if (snap.worstDmg !== prev.worstDmg) {
        for (const [id, v] of snap.worstDmg) {
          if (prev.worstDmg.get(id) !== v) map.setFeatureState({ source: 'buildings', id }, { dmg: v })
        }
        for (const id of prev.worstDmg.keys()) {
          if (!snap.worstDmg.has(id)) map.setFeatureState({ source: 'buildings', id }, { dmg: -1 })
        }
      }
      if (snap.burning !== prev.burning) {
        for (const id of snap.burning) {
          if (!prev.burning.has(id)) {
            map.setFeatureState({ source: 'buildings', id }, { burning: true })
            map.setFeatureState({ source: 'fire-points', id }, { burning: true })
          }
        }
        for (const id of prev.burning) {
          if (!snap.burning.has(id)) {
            map.setFeatureState({ source: 'buildings', id }, { burning: false })
            map.setFeatureState({ source: 'fire-points', id }, { burning: false })
          }
        }
      }
      if (snap.blocked !== prev.blocked) {
        for (const id of snap.blocked) {
          if (!prev.blocked.has(id)) map.setFeatureState({ source: 'roads', id }, { blocked: true })
        }
        for (const id of prev.blocked) {
          if (!snap.blocked.has(id)) map.setFeatureState({ source: 'roads', id }, { blocked: false })
        }
      }
      if (snap.flash !== prev.flash || snap.admitted !== prev.admitted) {
        for (const [id, { el }] of hospMarkersRef.current) {
          el.textContent = `${snap.admitted.get(id) || 0}/${capacityRef.current[id] ?? 0}`
          el.classList.toggle('full', snap.flash.has(id))
        }
        for (const id of snap.flash) {
          if (!prev.flash.has(id)) map.setFeatureState({ source: 'hospitals', id }, { full: true })
        }
        for (const id of prev.flash) {
          if (!snap.flash.has(id)) map.setFeatureState({ source: 'hospitals', id }, { full: false })
        }
      }
      lastPaintRef.current = snap
    }

    map.getSource('ambulances').setData({
      type: 'FeatureCollection',
      features: derived.ambulances.map((a) => ({
        type: 'Feature',
        geometry: { type: 'Point', coordinates: [a.lon, a.lat] },
        properties: {},
      })),
    })
  }, [derived, ready])

  // ---- Fire flicker: one rAF animating the two fire layers' radii (constant paint values are
  //      uniforms — cost is independent of how many buildings burn). Runs only while any burn. ----
  const hasFires = derived.burningCount > 0
  useEffect(() => {
    const map = mapRef.current
    if (!ready || !map || !hasFires || !map.getLayer('fires-glow')) return
    let raf
    const step = (ts) => {
      // ~0.5s organic flicker, matching the old CSS keyframes (scale 0.85–1.15).
      const f = 1 + 0.15 * Math.sin((ts / 500) * Math.PI * 2) + 0.06 * Math.sin((ts / 173) * Math.PI * 2)
      map.setPaintProperty('fires-glow', 'circle-radius', FIRE_GLOW_R * f)
      map.setPaintProperty('fires-core', 'circle-radius', FIRE_CORE_R * f)
      raf = requestAnimationFrame(step)
    }
    raf = requestAnimationFrame(step)
    return () => cancelAnimationFrame(raf)
  }, [hasFires, ready])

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

  const toggleHeatmap = useCallback(() => setShowHeatmap((v) => !v), [])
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
            <Counter label="Tick" value={`${floorCursor}/${horizon}`} />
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
            <CapacityGraph data={series} cursorTick={dashTick} horizon={horizon} />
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
        <div className="tickread">t {floorCursor} / {horizon}</div>
        <div className="speeds">
          {SPEEDS.map((s) => (
            <button key={s.v} className={speed === s.v ? 'sp active' : 'sp'}
              onClick={() => setSpeed(s.v)}>{s.label}</button>
          ))}
        </div>
      </div>

      <Legend showHeatmap={showHeatmap} onToggleHeatmap={toggleHeatmap} />
    </>
  )
}

const Counter = memo(function Counter({ label, value, tone }) {
  return (
    <div className={`counter-box ${tone || ''}`}>
      <div className="cv">{value}</div>
      <div className="cl">{label}</div>
    </div>
  )
})

// SVG donut of building counts by worst damage state at the cursor (uses the damage palette).
const DamageDonut = memo(function DamageDonut({ counts, total }) {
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
})

const HospitalTable = memo(function HospitalTable({ rows }) {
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
})

// Recharts line graph; memoized so it only re-renders when the series or the throttled cursor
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

const AlertsFeed = memo(function AlertsFeed({ alerts }) {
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
})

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

const Legend = memo(function Legend({ showHeatmap, onToggleHeatmap }) {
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
})

export default App
