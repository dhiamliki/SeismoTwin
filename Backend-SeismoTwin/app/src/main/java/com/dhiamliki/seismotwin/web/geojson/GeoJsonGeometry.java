package com.dhiamliki.seismotwin.web.geojson;

/** A GeoJSON geometry: {@code type} is "Point"/"LineString"/"Polygon"; coordinates are lon/lat. */
public record GeoJsonGeometry(String type, Object coordinates) {

    public static GeoJsonGeometry point(double lon, double lat) {
        return new GeoJsonGeometry("Point", new double[]{lon, lat});
    }

    public static GeoJsonGeometry lineString(double[][] coords) {
        return new GeoJsonGeometry("LineString", coords);
    }

    /** {@code ring} is a single closed [lon,lat] ring; wrapped as a Polygon's one linear ring. */
    public static GeoJsonGeometry polygon(double[][] ring) {
        return new GeoJsonGeometry("Polygon", new double[][][]{ring});
    }
}
