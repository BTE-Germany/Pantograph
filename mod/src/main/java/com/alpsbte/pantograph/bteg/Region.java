package com.alpsbte.pantograph.bteg;

import com.alpsbte.pantograph.map.MapView;
import com.alpsbte.pantograph.projection.GeoPos;
import java.util.List;

/**
 * A region of BTE Germany's map or of buildtheearth.net, as their lists have it.
 *
 * @param type    "default", "plot" or "event"
 * @param world   whether it is one of buildtheearth.net, outside of Germany
 * @param city    may be null; for one of buildtheearth.net its name, which only its details have
 * @param polygon without the closing point
 * @param outline the polygon in Web Mercator, x and y alternating, each 0..1 across the world
 * @param bounds  of the outline: minX, minY, maxX, maxY
 */
public record Region(String id, String type, boolean finished, boolean world, String city, List<GeoPos> polygon, double[] outline, double[] bounds) {

	private static final int FINISHED = 0x22C55E;
	private static final int IN_PROGRESS = 0xF97316;
	private static final int PLOT = 0x3B82F6;
	private static final int EVENT = 0xEF4444;

	public static Region of(String id, String type, boolean finished, String city, List<GeoPos> polygon) {
		return of(id, type, finished, false, city, polygon);
	}

	static Region ofWorld(String id, boolean finished, String name, List<GeoPos> polygon) {
		return of(id, "default", finished, true, name, polygon);
	}

	private static Region of(String id, String type, boolean finished, boolean world, String city, List<GeoPos> polygon) {
		double[] outline = new double[2 * polygon.size()];
		double[] bounds = {Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE};
		for (int i = 0; i < polygon.size(); i++) {
			double x = MapView.mercatorX(polygon.get(i).lon());
			double y = MapView.mercatorY(polygon.get(i).lat());
			outline[2 * i] = x;
			outline[2 * i + 1] = y;
			bounds[0] = Math.min(bounds[0], x);
			bounds[1] = Math.min(bounds[1], y);
			bounds[2] = Math.max(bounds[2], x);
			bounds[3] = Math.max(bounds[3], y);
		}
		return new Region(id, type, finished, world, city, List.copyOf(polygon), outline, bounds);
	}

	/** What the website calls its state: a key of the translations, too. */
	public String status() {
		return switch (this.type) {
			case "plot", "event" -> this.type;
			default -> this.finished ? "finished" : "in_progress";
		};
	}

	/** As on the website. */
	public int rgb() {
		return switch (this.status()) {
			case "plot" -> PLOT;
			case "event" -> EVENT;
			case "finished" -> FINISHED;
			default -> IN_PROGRESS;
		};
	}

	boolean contains(GeoPos pos) {
		return this.contains(MapView.mercatorX(pos.lon()), MapView.mercatorY(pos.lat()));
	}

	private boolean contains(double x, double y) {
		if (x < this.bounds[0] || y < this.bounds[1] || x > this.bounds[2] || y > this.bounds[3]) {
			return false;
		}
		boolean inside = false;
		for (int i = 0, j = this.outline.length - 2; i < this.outline.length; j = i, i += 2) {
			double yi = this.outline[i + 1];
			double yj = this.outline[j + 1];
			if ((yi > y) != (yj > y) && x < (this.outline[j] - this.outline[i]) * (y - yi) / (yj - yi) + this.outline[i]) {
				inside = !inside;
			}
		}
		return inside;
	}

	/** A spot in it to go to: its middle, or a corner if that is outside. */
	public GeoPos spot() {
		double lat = 0;
		double lon = 0;
		for (GeoPos corner : this.polygon) {
			lat += corner.lat() / this.polygon.size();
			lon += corner.lon() / this.polygon.size();
		}
		GeoPos middle = new GeoPos(lat, lon);
		return this.contains(middle) ? middle : this.polygon.getFirst();
	}
}
