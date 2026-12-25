package com.alpsbte.pantograph.tiles;

import java.util.List;

/**
 * An area on the map: closed rings of longitudes and latitudes, of which those inside another are holes (or islands in
 * them).
 */
public final class GeoArea {

	/** Where a rectangle is, seen from an area. */
	public enum Relation {
		OUTSIDE,
		/** The area's border runs through the rectangle. */
		BORDER,
		INSIDE
	}

	/** Each ring as lon, lat, lon, lat, ... without the closing point. */
	private final List<double[]> rings;
	private final GeoBounds bounds;

	public GeoArea(List<double[]> rings) {
		this.rings = List.copyOf(rings);
		double minLat = Double.POSITIVE_INFINITY;
		double minLon = Double.POSITIVE_INFINITY;
		double maxLat = Double.NEGATIVE_INFINITY;
		double maxLon = Double.NEGATIVE_INFINITY;
		for (double[] ring : this.rings) {
			for (int i = 0; i < ring.length; i += 2) {
				minLon = Math.min(minLon, ring[i]);
				maxLon = Math.max(maxLon, ring[i]);
				minLat = Math.min(minLat, ring[i + 1]);
				maxLat = Math.max(maxLat, ring[i + 1]);
			}
		}
		this.bounds = new GeoBounds(minLat, minLon, maxLat, maxLon);
	}

	public GeoBounds bounds() {
		return this.bounds;
	}

	public Relation relation(GeoBounds box) {
		if (!this.bounds.intersects(box)) {
			return Relation.OUTSIDE;
		}
		for (double[] ring : this.rings) {
			for (int i = 0, j = ring.length - 2; i < ring.length; j = i, i += 2) {
				if (crosses(box, ring[j], ring[j + 1], ring[i], ring[i + 1])) {
					return Relation.BORDER;
				}
			}
		}
		// The border isn't in it, so all of it is on the same side.
		return this.contains((box.minLat() + box.maxLat()) / 2, (box.minLon() + box.maxLon()) / 2) ? Relation.INSIDE : Relation.OUTSIDE;
	}

	/** Even-odd rule: every ring around the point turns inside into outside and back. */
	public boolean contains(double lat, double lon) {
		boolean inside = false;
		for (double[] ring : this.rings) {
			for (int i = 0, j = ring.length - 2; i < ring.length; j = i, i += 2) {
				double lonA = ring[i];
				double latA = ring[i + 1];
				double lonB = ring[j];
				double latB = ring[j + 1];
				if ((latA > lat) != (latB > lat) && lon < (lonB - lonA) * (lat - latA) / (latB - latA) + lonA) {
					inside = !inside;
				}
			}
		}
		return inside;
	}

	/** Whether a line from a to b touches the rectangle: its ends aren't both beyond one side, nor all corners beside it. */
	private static boolean crosses(GeoBounds box, double lonA, double latA, double lonB, double latB) {
		if (Math.max(lonA, lonB) < box.minLon() || Math.min(lonA, lonB) > box.maxLon()
				|| Math.max(latA, latB) < box.minLat() || Math.min(latA, latB) > box.maxLat()) {
			return false;
		}
		double dLon = lonB - lonA;
		double dLat = latB - latA;
		double a = dLon * (box.minLat() - latA) - dLat * (box.minLon() - lonA);
		double b = dLon * (box.minLat() - latA) - dLat * (box.maxLon() - lonA);
		double c = dLon * (box.maxLat() - latA) - dLat * (box.minLon() - lonA);
		double d = dLon * (box.maxLat() - latA) - dLat * (box.maxLon() - lonA);
		return !(a > 0 && b > 0 && c > 0 && d > 0) && !(a < 0 && b < 0 && c < 0 && d < 0);
	}
}
