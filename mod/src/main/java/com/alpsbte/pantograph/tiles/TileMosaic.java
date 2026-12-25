package com.alpsbte.pantograph.tiles;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A layer put together from the map services (WMS) of several areas next to each other: which of them a tile needs.
 * Thread-safe.
 */
public final class TileMosaic {

	/** Half the side of the Web Mercator square, in its metres. */
	private static final double MERCATOR_EXTENT = 20037508.342789244;
	/**
	 * How far around a tile an area still counts as in it, in degrees of latitude (about 300 m): the areas' borders are
	 * simplified, and their imagery reaches a bit beyond them.
	 */
	private static final double MARGIN = 0.003;
	private static final int REMEMBERED_TILES = 4096;

	/**
	 * One area with the service that has its imagery.
	 *
	 * @param service    the service's address, without a query
	 * @param layers     its layers to ask for
	 * @param parameters more parameters of the request, or empty
	 * @param whitePads  whether the service fills up its images with white where it has none, instead of leaving them see-through
	 */
	public record Part(String id, GeoArea area, String service, String layers, String parameters, boolean whitePads, Credit credit) {

		/**
		 * The request for a tile.
		 *
		 * @param transparent whether to get an image that is see-through beyond the imagery (PNG) instead of a smaller one (JPEG)
		 */
		public URI uri(TileKey key, boolean transparent) {
			double side = 2 * MERCATOR_EXTENT / TileKey.tilesPerSide(key.z());
			double west = -MERCATOR_EXTENT + key.x() * side;
			double north = MERCATOR_EXTENT - key.y() * side;
			// One style per layer; empty is the default one.
			String styles = ",".repeat((int) this.layers.chars().filter(c -> c == ',').count());
			return URI.create(this.service + "?SERVICE=WMS&VERSION=1.3.0&REQUEST=GetMap&LAYERS=" + this.layers + "&STYLES=" + styles
					+ "&CRS=EPSG:3857&BBOX=" + String.format(Locale.ROOT, "%.4f,%.4f,%.4f,%.4f", west, north - side, west + side, north)
					+ "&WIDTH=" + TileSource.TILE_SIZE + "&HEIGHT=" + TileSource.TILE_SIZE
					+ (transparent ? "&FORMAT=image/png&TRANSPARENT=TRUE" : "&FORMAT=image/jpeg") + this.parameters);
		}
	}

	/**
	 * The parts a tile needs, in the order to look for imagery in them.
	 *
	 * @param whole whether the first part has all of the tile
	 */
	public record Selection(List<Part> parts, boolean whole) {}

	private static final Selection NOTHING = new Selection(List.of(), false);

	private final List<Part> parts;
	private final Map<TileKey, Selection> selections = new LinkedHashMap<>(256, 0.75f, true) {
		@Override
		protected boolean removeEldestEntry(Map.Entry<TileKey, Selection> eldest) {
			return this.size() > REMEMBERED_TILES;
		}
	};

	/** @param parts where two overlap at a tile's centre, the first goes first */
	public TileMosaic(List<Part> parts) {
		this.parts = List.copyOf(parts);
	}

	public List<Part> parts() {
		return this.parts;
	}

	public Selection select(TileKey key) {
		synchronized (this.selections) {
			return this.selections.computeIfAbsent(key, this::find);
		}
	}

	private Selection find(TileKey key) {
		GeoBounds tile = GeoBounds.ofTile(key);
		double lat = (tile.minLat() + tile.maxLat()) / 2;
		double lon = (tile.minLon() + tile.maxLon()) / 2;
		double lonMargin = MARGIN / Math.cos(Math.toRadians(lat));
		GeoBounds around = new GeoBounds(tile.minLat() - MARGIN, tile.minLon() - lonMargin, tile.maxLat() + MARGIN, tile.maxLon() + lonMargin);
		List<Part> found = new ArrayList<>();
		int inCentre = 0;
		for (Part part : this.parts) {
			GeoArea.Relation relation = part.area().relation(around);
			if (relation == GeoArea.Relation.INSIDE) {
				return new Selection(List.of(part), true);
			}
			if (relation == GeoArea.Relation.BORDER) {
				// The area in the middle has most of the tile: often the others aren't needed then.
				if (part.area().contains(lat, lon)) {
					found.add(inCentre++, part);
				} else {
					found.add(part);
				}
			}
		}
		return found.isEmpty() ? NOTHING : new Selection(List.copyOf(found), false);
	}
}
