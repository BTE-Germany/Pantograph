package com.alpsbte.pantograph.bteg;

import com.alpsbte.pantograph.projection.GeoPos;
import java.util.ArrayList;
import java.util.List;

/** Math on region outlines. They are small, so distances are measured on a plane that touches the earth at them. */
final class RegionGeometry {

	private static final double EARTH_RADIUS = 6371008.8;

	private RegionGeometry() {}

	/** In square metres. */
	static double area(List<GeoPos> outline) {
		double[][] points = plane(outline);
		double area = 0;
		for (int i = 0, j = points.length - 1; i < points.length; j = i++) {
			area += points[j][0] * points[i][1] - points[i][0] * points[j][1];
		}
		return Math.abs(area) / 2;
	}

	/** Whether the closed outline crosses or touches itself. */
	static boolean crossesItself(List<GeoPos> outline) {
		int n = outline.size();
		for (int i = 0; i < n; i++) {
			GeoPos a = outline.get(i);
			GeoPos b = outline.get((i + 1) % n);
			for (int j = i + 1; j < n; j++) {
				GeoPos c = outline.get(j);
				GeoPos d = outline.get((j + 1) % n);
				boolean next = j == i + 1;
				boolean previous = (j + 1) % n == i;
				if (next || previous) {
					// They share a corner; the one must not lead back along the other.
					GeoPos shared = next ? b : a;
					GeoPos from = next ? a : b;
					GeoPos to = next ? d : c;
					if (n > 2 && cross(shared, from, to) == 0 && dot(shared, from, to) > 0) {
						return true;
					}
				} else if (touch(a, b, c, d)) {
					return true;
				}
			}
		}
		return false;
	}

	private static boolean touch(GeoPos a, GeoPos b, GeoPos c, GeoPos d) {
		double abc = cross(a, b, c);
		double abd = cross(a, b, d);
		double cda = cross(c, d, a);
		double cdb = cross(c, d, b);
		if (abc * abd < 0 && cda * cdb < 0) {
			return true;
		}
		return abc == 0 && between(a, b, c) || abd == 0 && between(a, b, d) || cda == 0 && between(c, d, a) || cdb == 0 && between(c, d, b);
	}

	private static double cross(GeoPos origin, GeoPos a, GeoPos b) {
		return (a.lon() - origin.lon()) * (b.lat() - origin.lat()) - (a.lat() - origin.lat()) * (b.lon() - origin.lon());
	}

	private static double dot(GeoPos origin, GeoPos a, GeoPos b) {
		return (a.lon() - origin.lon()) * (b.lon() - origin.lon()) + (a.lat() - origin.lat()) * (b.lat() - origin.lat());
	}

	private static boolean between(GeoPos a, GeoPos b, GeoPos p) {
		return p.lon() >= Math.min(a.lon(), b.lon()) && p.lon() <= Math.max(a.lon(), b.lon())
				&& p.lat() >= Math.min(a.lat(), b.lat()) && p.lat() <= Math.max(a.lat(), b.lat());
	}

	/** The closed outline without the points that are less than {@code tolerance} metres from a straight line between others. */
	static List<GeoPos> simplified(List<GeoPos> outline, double tolerance) {
		if (outline.size() < 4) {
			return outline;
		}
		double[][] points = plane(outline);
		// From the first point there and back again: the one furthest from it is a corner, too.
		int furthest = 0;
		for (int i = 1; i < points.length; i++) {
			if (distance(points[i], points[0]) > distance(points[furthest], points[0])) {
				furthest = i;
			}
		}
		boolean[] keep = new boolean[points.length + 1];
		keep[0] = true;
		keep[furthest] = true;
		keepCorners(points, 0, furthest, tolerance, keep);
		keepCorners(points, furthest, points.length, tolerance, keep);
		List<GeoPos> simplified = new ArrayList<>();
		for (int i = 0; i < points.length; i++) {
			if (keep[i]) {
				simplified.add(outline.get(i));
			}
		}
		// The first may be in the middle of an edge.
		if (simplified.size() > 3 && toLine(points[0], plane(outline, simplified.getLast()), plane(outline, simplified.get(1))) < tolerance) {
			simplified.removeFirst();
		}
		return simplified;
	}

	private static void keepCorners(double[][] points, int from, int to, double tolerance, boolean[] keep) {
		double[] end = points[to % points.length];
		int furthest = -1;
		double distance = tolerance;
		for (int i = from + 1; i < to; i++) {
			double away = toLine(points[i], points[from], end);
			if (away >= distance) {
				distance = away;
				furthest = i;
			}
		}
		if (furthest >= 0) {
			keep[furthest] = true;
			keepCorners(points, from, furthest, tolerance, keep);
			keepCorners(points, furthest, to, tolerance, keep);
		}
	}

	private static double toLine(double[] point, double[] a, double[] b) {
		double dx = b[0] - a[0];
		double dy = b[1] - a[1];
		double length = dx * dx + dy * dy;
		double t = length == 0 ? 0 : Math.clamp(((point[0] - a[0]) * dx + (point[1] - a[1]) * dy) / length, 0, 1);
		return Math.hypot(point[0] - a[0] - t * dx, point[1] - a[1] - t * dy);
	}

	private static double distance(double[] a, double[] b) {
		return Math.hypot(a[0] - b[0], a[1] - b[1]);
	}

	/** In metres from the outline's first point. */
	private static double[][] plane(List<GeoPos> outline) {
		return outline.stream().map(pos -> plane(outline, pos)).toArray(double[][]::new);
	}

	private static double[] plane(List<GeoPos> outline, GeoPos pos) {
		GeoPos origin = outline.getFirst();
		return new double[] {Math.toRadians(pos.lon() - origin.lon()) * Math.cos(Math.toRadians(origin.lat())) * EARTH_RADIUS,
				Math.toRadians(pos.lat() - origin.lat()) * EARTH_RADIUS};
	}
}
