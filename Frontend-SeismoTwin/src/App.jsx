import { useEffect, useRef } from 'react'
import maplibregl from 'maplibre-gl'
import 'maplibre-gl/dist/maplibre-gl.css'

const MONASTIR = [10.8113, 35.7643]

// Building colors by type (kept in sync with the legend below).
const TYPE_COLORS = {
  CONCRETE: '#9e9e9e',
  STEEL: '#2b6cb0',
  BRICK: '#c0532b',
  WOOD: '#2f855a',
}

function App() {
  const mapContainer = useRef(null)

  useEffect(() => {
    const map = new maplibregl.Map({
      container: mapContainer.current,
      style: 'https://demotiles.maplibre.org/style.json',
      center: MONASTIR,
      zoom: 13,
    })
    map.addControl(new maplibregl.NavigationControl(), 'top-right')

    map.on('load', async () => {
      let city
      try {
        city = await (await fetch('/api/city')).json()
      } catch (err) {
        console.error('/api/city failed', err)
        return
      }

      map.addSource('roads', { type: 'geojson', data: city.roads })
      map.addSource('buildings', { type: 'geojson', data: city.buildings })
      map.addSource('hospitals', { type: 'geojson', data: city.hospitals })

      // Roads under buildings under hospitals (draw order = insertion order).
      map.addLayer({
        id: 'roads',
        type: 'line',
        source: 'roads',
        layout: { 'line-cap': 'round', 'line-join': 'round' },
        paint: {
          'line-color': ['case', ['get', 'isBridge'], '#e53e3e', '#6b7280'],
          'line-width': ['case', ['get', 'isBridge'], 6, 2.5],
        },
      })

      map.addLayer({
        id: 'buildings',
        type: 'circle',
        source: 'buildings',
        paint: {
          'circle-radius': 6,
          'circle-color': [
            'match',
            ['get', 'type'],
            'CONCRETE', TYPE_COLORS.CONCRETE,
            'STEEL', TYPE_COLORS.STEEL,
            'BRICK', TYPE_COLORS.BRICK,
            'WOOD', TYPE_COLORS.WOOD,
            '#000000',
          ],
          'circle-stroke-color': '#ffffff',
          'circle-stroke-width': 1.5,
        },
      })

      map.addLayer({
        id: 'hospitals',
        type: 'circle',
        source: 'hospitals',
        paint: {
          'circle-radius': 10,
          'circle-color': '#ffffff',
          'circle-stroke-color': '#d00000',
          'circle-stroke-width': 4,
        },
      })

      // Fit the whole town in view.
      const bounds = new maplibregl.LngLatBounds()
      for (const fc of [city.buildings, city.roads, city.hospitals]) {
        for (const f of fc.features) {
          const g = f.geometry
          if (g.type === 'Point') bounds.extend(g.coordinates)
          else if (g.type === 'LineString') g.coordinates.forEach((c) => bounds.extend(c))
        }
      }
      if (!bounds.isEmpty()) map.fitBounds(bounds, { padding: 60, maxZoom: 15 })

      // Popups for buildings and hospitals.
      const rows = (obj, keys) =>
        keys.map(([k, label]) => `<div><b>${label}:</b> ${obj[k]}</div>`).join('')

      map.on('click', 'buildings', (e) => {
        const p = e.features[0].properties
        new maplibregl.Popup()
          .setLngLat(e.lngLat)
          .setHTML(
            `<strong>Building ${p.id}</strong>` +
              rows(p, [
                ['type', 'Type'],
                ['yearBuilt', 'Year built'],
                ['floors', 'Floors'],
                ['population', 'Population'],
              ]),
          )
          .addTo(map)
      })

      map.on('click', 'hospitals', (e) => {
        const p = e.features[0].properties
        new maplibregl.Popup()
          .setLngLat(e.lngLat)
          .setHTML(
            `<strong>Hospital ${p.id}</strong>` +
              rows(p, [
                ['beds', 'Beds'],
                ['icuBeds', 'ICU beds'],
              ]),
          )
          .addTo(map)
      })

      for (const layer of ['buildings', 'hospitals']) {
        map.on('mouseenter', layer, () => (map.getCanvas().style.cursor = 'pointer'))
        map.on('mouseleave', layer, () => (map.getCanvas().style.cursor = ''))
      }
    })

    return () => map.remove()
  }, [])

  return (
    <>
      <div ref={mapContainer} style={{ position: 'absolute', inset: 0 }} />
      <Legend />
    </>
  )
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
    <div
      style={{
        position: 'absolute',
        bottom: 16,
        left: 16,
        background: 'rgba(255,255,255,0.95)',
        color: '#1a202c',
        padding: '10px 14px',
        borderRadius: 8,
        font: '13px system-ui, sans-serif',
        boxShadow: '0 2px 8px rgba(0,0,0,0.25)',
        zIndex: 1,
      }}
    >
      <div style={{ fontWeight: 600, marginBottom: 6 }}>Legend</div>
      {Object.entries(TYPE_COLORS).map(([type, color]) => (
        <div key={type} style={row}>
          <span style={swatch(color)} />
          {type}
        </div>
      ))}
      <div style={row}>
        <span style={swatch('#fff', '4px solid #d00000')} />
        Hospital
      </div>
      <div style={row}>
        <span style={{ ...swatch('#e53e3e'), borderRadius: 2, height: 6 }} />
        Bridge
      </div>
      <div style={row}>
        <span style={{ ...swatch('#6b7280'), borderRadius: 2, height: 4 }} />
        Road
      </div>
    </div>
  )
}

export default App
