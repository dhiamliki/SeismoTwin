import { useEffect, useRef } from 'react'
import maplibregl from 'maplibre-gl'
import 'maplibre-gl/dist/maplibre-gl.css'

function App() {
  const mapContainer = useRef(null)

  useEffect(() => {
    const map = new maplibregl.Map({
      container: mapContainer.current,
      style: 'https://demotiles.maplibre.org/style.json',
      center: [0, 20],
      zoom: 1.5,
    })

    fetch('/api/health')
      .then((r) => r.json())
      .then((data) => console.log('/api/health ->', data))
      .catch((err) => console.error('/api/health failed', err))

    return () => map.remove()
  }, [])

  return <div ref={mapContainer} style={{ position: 'absolute', inset: 0 }} />
}

export default App
