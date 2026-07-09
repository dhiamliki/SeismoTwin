package com.dhiamliki.seismotwin.web.geojson;

/** The city world as three GeoJSON FeatureCollections. */
public record CityGeoJson(GeoJsonFeatureCollection buildings,
                          GeoJsonFeatureCollection roads,
                          GeoJsonFeatureCollection hospitals) {
}
