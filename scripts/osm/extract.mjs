// Offline, run-once OSM extraction for SeismoTwin.
//
// Queries the Overpass API for a city centre and writes ONE committed file under data/ that a
// later Java importer consumes. The running app never touches Overpass — this script is the
// whole online dependency, run by hand.
//
//   node scripts/osm/extract.mjs                                  # default: Monastir
//   node scripts/osm/extract.mjs Tunis 36.8008 10.1817 tunis.json # <name> <lat> <lon> <outFile>
//
// (Node 18+, built-in fetch; no external deps.)

import { mkdir, writeFile } from 'node:fs/promises'
import { dirname, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

// City target: CLI args (name lat lon outFile) or the Monastir default (unchanged behaviour).
const ARGV = process.argv.slice(2)
const CITY = ARGV.length >= 4
  ? { name: ARGV[0], lat: parseFloat(ARGV[1]), lon: parseFloat(ARGV[2]), out: ARGV[3] }
  : { name: 'Monastir', lat: 35.7643, lon: 10.8113, out: 'monastir.json' }

const CENTER = { lat: CITY.lat, lon: CITY.lon }
const BBOX_DELTA = 0.013 // ~ ±1.45 km — wide enough to cover the 1400 m building radius
const BUILDING_MAX_M = 1400
const BUILDING_MAX_COUNT = 1200
const LEVEL_HEIGHT_M = 3.0

const DRIVABLE =
  '^(motorway|trunk|primary|secondary|tertiary|unclassified|residential|service)$'

const ENDPOINTS = [
  'https://overpass-api.de/api/interpreter',
  'https://overpass.kumi.systems/api/interpreter',
]

const __dirname = dirname(fileURLToPath(import.meta.url))
const OUT_PATH = resolve(__dirname, '../../data', CITY.out)

// ---------- geometry helpers ----------
function haversine(lat1, lon1, lat2, lon2) {
  const R = 6_371_000
  const dLat = ((lat2 - lat1) * Math.PI) / 180
  const dLon = ((lon2 - lon1) * Math.PI) / 180
  const a =
    Math.sin(dLat / 2) ** 2 +
    Math.cos((lat1 * Math.PI) / 180) *
      Math.cos((lat2 * Math.PI) / 180) *
      Math.sin(dLon / 2) ** 2
  return 2 * R * Math.asin(Math.min(1, Math.sqrt(a)))
}

// Polygon centroid (shoelace) for a closed [lon,lat] ring; falls back to the
// vertex average for degenerate (zero-area) rings.
function polygonCentroid(ring) {
  let area = 0
  let cx = 0
  let cy = 0
  for (let i = 0; i < ring.length - 1; i++) {
    const [x0, y0] = ring[i]
    const [x1, y1] = ring[i + 1]
    const f = x0 * y1 - x1 * y0
    area += f
    cx += (x0 + x1) * f
    cy += (y0 + y1) * f
  }
  area *= 0.5
  if (Math.abs(area) < 1e-14) {
    const n = ring.length
    let sx = 0
    let sy = 0
    for (const [x, y] of ring) {
      sx += x
      sy += y
    }
    return [sx / n, sy / n]
  }
  return [cx / (6 * area), cy / (6 * area)]
}

// ---------- Overpass ----------
function buildQuery() {
  const s = CENTER.lat - BBOX_DELTA
  const w = CENTER.lon - BBOX_DELTA
  const n = CENTER.lat + BBOX_DELTA
  const e = CENTER.lon + BBOX_DELTA
  const bbox = `(${s},${w},${n},${e})`
  return `[out:json][timeout:90];
(
  way["highway"~"${DRIVABLE}"]${bbox};
  way["building"]${bbox};
  node["amenity"="hospital"]${bbox};
  way["amenity"="hospital"]${bbox};
);
out body;
>;
out skel qt;`
}

async function fetchOnce(endpoint, query, timeoutMs) {
  const ctrl = new AbortController()
  const timer = setTimeout(() => ctrl.abort(), timeoutMs)
  try {
    const res = await fetch(endpoint, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/x-www-form-urlencoded',
        Accept: 'application/json',
        'User-Agent': 'SeismoTwin-OSM-Extract/1.0 (run-once city seed; https://github.com/dhiamliki/SeismoTwin)',
      },
      body: 'data=' + encodeURIComponent(query),
      signal: ctrl.signal,
    })
    if (!res.ok) throw new Error(`HTTP ${res.status}`)
    return await res.json()
  } finally {
    clearTimeout(timer)
  }
}

// Primary endpoint: try, retry once on failure; then fall back to the mirror.
async function fetchOverpass(query) {
  const attempts = [
    [ENDPOINTS[0], 'primary'],
    [ENDPOINTS[0], 'primary retry'],
    [ENDPOINTS[1], 'fallback mirror'],
  ]
  let lastErr
  for (let i = 0; i < attempts.length; i++) {
    const [endpoint, label] = attempts[i]
    try {
      console.log(`Querying Overpass (${label}): ${endpoint}`)
      return await fetchOnce(endpoint, query, 120_000)
    } catch (err) {
      lastErr = err
      console.warn(`  ${label} failed: ${err.message}`)
      if (i < attempts.length - 1) await new Promise((r) => setTimeout(r, 5_000))
    }
  }
  throw new Error(`All Overpass attempts failed: ${lastErr?.message}`)
}

// ---------- graph ----------
// Keep only the largest connected component so routing always succeeds.
function largestComponent(nodeIds, adjacency) {
  const seen = new Set()
  let best = new Set()
  let components = 0
  for (const start of nodeIds) {
    if (seen.has(start)) continue
    components++
    const comp = new Set()
    const stack = [start]
    seen.add(start)
    while (stack.length) {
      const u = stack.pop()
      comp.add(u)
      for (const v of adjacency.get(u) || []) {
        if (!seen.has(v)) {
          seen.add(v)
          stack.push(v)
        }
      }
    }
    if (comp.size > best.size) best = comp
  }
  return { best, components }
}

function parseHeight(tags) {
  if (!tags) return null
  if (tags.height != null) {
    const h = parseFloat(String(tags.height).replace(',', '.'))
    if (Number.isFinite(h) && h > 0) return h
  }
  if (tags['building:levels'] != null) {
    const lv = parseFloat(String(tags['building:levels']).replace(',', '.'))
    if (Number.isFinite(lv) && lv > 0) return Math.round(lv * LEVEL_HEIGHT_M * 10) / 10
  }
  return null
}

// ---------- main ----------
async function main() {
  const data = await fetchOverpass(buildQuery())
  const elements = data.elements || []

  const nodeCoord = new Map() // osmId -> {lat, lon}
  const ways = []
  const hospitalNodes = []
  for (const el of elements) {
    if (el.type === 'node') {
      nodeCoord.set(el.id, { lat: el.lat, lon: el.lon })
      if (el.tags && el.tags.amenity === 'hospital') hospitalNodes.push(el)
    } else if (el.type === 'way') {
      ways.push(el)
    }
  }

  // --- roads ---
  const roadWays = ways.filter(
    (w) => w.tags && w.tags.highway && new RegExp(DRIVABLE).test(w.tags.highway),
  )
  const edgeByPair = new Map() // "a|b" (sorted) -> edge
  const adjacency = new Map()
  const link = (a, b) => {
    if (!adjacency.has(a)) adjacency.set(a, new Set())
    if (!adjacency.has(b)) adjacency.set(b, new Set())
    adjacency.get(a).add(b)
    adjacency.get(b).add(a)
  }
  for (const w of roadWays) {
    const isBridge = !!(w.tags.bridge && w.tags.bridge !== 'no')
    const nodes = w.nodes || []
    for (let i = 0; i < nodes.length - 1; i++) {
      const a = nodes[i]
      const b = nodes[i + 1]
      if (a === b) continue
      const ca = nodeCoord.get(a)
      const cb = nodeCoord.get(b)
      if (!ca || !cb) continue
      const key = a < b ? `${a}|${b}` : `${b}|${a}`
      link(a, b)
      const existing = edgeByPair.get(key)
      if (existing) {
        existing.isBridge = existing.isBridge || isBridge
        continue
      }
      edgeByPair.set(key, {
        from: a,
        to: b,
        lengthMeters: Math.round(haversine(ca.lat, ca.lon, cb.lat, cb.lon) * 100) / 100,
        isBridge,
      })
    }
  }

  const roadNodeIds = [...adjacency.keys()]
  const { best: keep, components } = largestComponent(roadNodeIds, adjacency)

  const roadNodes = [...keep]
    .map((id) => ({ id: `n${id}`, lon: nodeCoord.get(id).lon, lat: nodeCoord.get(id).lat }))
    .sort((a, b) => a.id.localeCompare(b.id))
  let ei = 0
  const roadEdges = []
  for (const e of edgeByPair.values()) {
    if (!keep.has(e.from) || !keep.has(e.to)) continue
    roadEdges.push({
      id: `e${ei++}`,
      fromNodeId: `n${e.from}`,
      toNodeId: `n${e.to}`,
      lengthMeters: e.lengthMeters,
      isBridge: e.isBridge,
    })
  }

  // --- buildings ---
  const buildingWays = ways.filter((w) => w.tags && w.tags.building)
  const candidates = []
  for (const w of buildingWays) {
    const ring = (w.nodes || [])
      .map((id) => nodeCoord.get(id))
      .filter(Boolean)
      .map((c) => [c.lon, c.lat])
    if (ring.length < 3) continue
    // close the ring
    const [fx, fy] = ring[0]
    const [lx, ly] = ring[ring.length - 1]
    if (fx !== lx || fy !== ly) ring.push([fx, fy])
    if (ring.length < 4) continue
    const centroid = polygonCentroid(ring)
    const dist = haversine(CENTER.lat, CENTER.lon, centroid[1], centroid[0])
    if (dist > BUILDING_MAX_M) continue
    candidates.push({ footprint: ring, centroid, heightMeters: parseHeight(w.tags), dist })
  }
  candidates.sort((a, b) => a.dist - b.dist)
  const kept = candidates.slice(0, BUILDING_MAX_COUNT)
  const buildings = kept.map((b, i) => ({
    id: `b${i}`,
    footprint: b.footprint,
    centroid: b.centroid,
    heightMeters: b.heightMeters,
  }))

  // --- hospitals ---
  const hospCentroids = []
  for (const hn of hospitalNodes) hospCentroids.push([hn.lon, hn.lat])
  for (const w of ways) {
    if (!(w.tags && w.tags.amenity === 'hospital')) continue
    const ring = (w.nodes || [])
      .map((id) => nodeCoord.get(id))
      .filter(Boolean)
      .map((c) => [c.lon, c.lat])
    if (ring.length < 3) continue
    const [fx, fy] = ring[0]
    if (ring[ring.length - 1][0] !== fx || ring[ring.length - 1][1] !== fy) ring.push([fx, fy])
    hospCentroids.push(polygonCentroid(ring))
  }
  // synthesize up to 2 plausible in-town hospitals if OSM has too few
  const SYNTH = [
    [CENTER.lon + 0.0022, CENTER.lat + 0.0018],
    [CENTER.lon - 0.0025, CENTER.lat - 0.0012],
  ]
  let si = 0
  while (hospCentroids.length < 2 && si < SYNTH.length) hospCentroids.push(SYNTH[si++])
  const hospitals = hospCentroids.map((c, i) => ({ id: `h${i}`, centroid: c }))

  const out = {
    cityName: CITY.name,
    buildings,
    roadNodes,
    roadEdges,
    hospitals,
  }

  await mkdir(dirname(OUT_PATH), { recursive: true })
  await writeFile(OUT_PATH, JSON.stringify(out, null, 2) + '\n')

  // ---------- summary ----------
  const polysOk = buildings.filter((b) => b.footprint.length >= 4).length
  const withHeight = buildings.filter((b) => b.heightMeters != null).length
  const bridges = roadEdges.filter((e) => e.isBridge).length
  console.log(`\n=== data/${CITY.out} written (${CITY.name}) ===`)
  console.log(`buildings:        ${buildings.length} (polygons >=4 pts: ${polysOk})`)
  console.log(`  with real height:${withHeight}  |  null height: ${buildings.length - withHeight}`)
  console.log(`road nodes:       ${roadNodes.length}`)
  console.log(`road edges:       ${roadEdges.length} (bridges: ${bridges})`)
  console.log(`connected comps:  ${components} in raw graph -> kept largest (1)`)
  console.log(`hospitals:        ${hospitals.length}`)
  console.log(`path:             ${OUT_PATH}`)
}

main().catch((err) => {
  console.error(err)
  process.exit(1)
})
