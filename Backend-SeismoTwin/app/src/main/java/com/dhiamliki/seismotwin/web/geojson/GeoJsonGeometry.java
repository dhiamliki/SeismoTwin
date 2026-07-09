package com.dhiamliki.seismotwin.web.geojson;

/** A GeoJSON geometry: {@code type} is "Point" or "LineString"; coordinates are lon/lat. */
public record GeoJsonGeometry(String type, Object coordinates) {

    public static GeoJsonGeometry point(double lon, double lat) {
        return new GeoJsonGeometry("Point", new double[]{lon, lat});
    }

    public static GeoJsonGeometry lineString(double[][] coords) {
        return new GeoJsonGeometry("LineString", coords);
    }
}
