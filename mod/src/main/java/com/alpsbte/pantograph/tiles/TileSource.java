package com.alpsbte.pantograph.tiles;

import com.alpsbte.pantograph.tiles.vector.VectorTileMaker;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;

/**
 * A raster XYZ tile server (256 px Web Mercator tiles).
 *
 * @param urlTemplate URL with {z}, {x} and {y}
 * @param maxZoom     deepest zoom the server has
 * @param attribution credit shown on the map
 * @param id          folder and texture-name safe identifier, derived from the URL
 * @param whiteIsNoData whether near-white pixels mean "no imagery here" and are made transparent, so a
 *                      fallback layer shows through (national orthophotos pad their low zooms with white)
 * @param shortAttribution credit for small maps like the minimap
 * @param whiteTileIsMissing whether a completely white tile means "no tile here", so the fallback layer is
 *                      shown instead (maps that return white tiles outside their area; unlike
 *                      {@code whiteIsNoData}, white inside a tile stays, as it is part of the map)
 * @param minZoom     lowest zoom to show it at (its fallback layer shows further out)
 * @param mosaic      the services the tiles are put together from, instead of a tile server at {@code urlTemplate}; or null
 * @param drawn       how the tiles are drawn here, instead of a tile server at {@code urlTemplate}; or null
 */
public record TileSource(String urlTemplate, int maxZoom, String attribution, String id, boolean whiteIsNoData,
		String shortAttribution, boolean whiteTileIsMissing, int minZoom, TileMosaic mosaic, Drawn drawn) {

	/**
	 * Tiles drawn by the mod itself.
	 *
	 * @param maker    draws them
	 * @param coverage whether there is anything on a tile
	 */
	public record Drawn(TileMaker.Factory maker, Predicate<TileKey> coverage) {}

	public static final int TILE_SIZE = 256;

	/** Tiles to make at once: a mosaic's services answer slowly and share the load, and vector tiles are mostly work for this computer. */
	private static final int MAKER_THREADS = 4;

	public static TileSource of(String urlTemplate, int maxZoom, String attribution) {
		return new TileSource(urlTemplate, maxZoom, attribution, idFor(urlTemplate), false, attribution, false, 0, null, null);
	}

	/** A source whose tiles are put together from several services; those have the credits. */
	public static TileSource of(TileMosaic mosaic, String id, int minZoom, int maxZoom) {
		return new TileSource("", maxZoom, "", id, false, "", false, minZoom, mosaic, null);
	}

	/** A source whose tiles are drawn from vector tiles, with the MapLibre style at a URL. */
	public static TileSource ofStyle(String styleUrl, int maxZoom, String attribution) {
		return new TileSource("", maxZoom, attribution, idFor(styleUrl) + "-v" + VectorTileMaker.VERSION, false, attribution, false, 0, null, new Drawn(
				(cache, http, userAgent) -> new VectorTileMaker(styleUrl, cache.resolveSibling("vector-data"), http, userAgent), key -> true));
	}

	/** A source whose tiles the mod draws itself. */
	public static TileSource of(Drawn drawn, String id, int maxZoom) {
		return new TileSource("", maxZoom, "", id, false, "", false, 0, null, drawn);
	}

	/**
	 * What makes the tiles if no server has them ready, else null.
	 *
	 * @param cache where the source's tiles are kept
	 */
	TileMaker maker(Path cache, HttpClient http, String userAgent) {
		if (this.mosaic != null) {
			return new MosaicFetcher(this.mosaic, http, userAgent);
		}
		return this.drawn == null ? null : this.drawn.maker().create(cache, http, userAgent);
	}

	public TileSource withWhiteAsNoData(boolean whiteIsNoData) {
		return new TileSource(this.urlTemplate, this.maxZoom, this.attribution, this.id, whiteIsNoData, this.shortAttribution,
				this.whiteTileIsMissing, this.minZoom, this.mosaic, this.drawn);
	}

	public TileSource withShortAttribution(String shortAttribution) {
		return new TileSource(this.urlTemplate, this.maxZoom, this.attribution, this.id, this.whiteIsNoData,
				shortAttribution == null || shortAttribution.isBlank() ? this.attribution : shortAttribution, this.whiteTileIsMissing,
				this.minZoom, this.mosaic, this.drawn);
	}

	public TileSource withWhiteTileAsMissing(boolean whiteTileIsMissing) {
		return new TileSource(this.urlTemplate, this.maxZoom, this.attribution, this.id, this.whiteIsNoData, this.shortAttribution,
				whiteTileIsMissing, this.minZoom, this.mosaic, this.drawn);
	}

	/** Whether there may be a tile: not further out than the source goes, nor away from all of a mosaic's parts. */
	public boolean has(TileKey key) {
		return key.z() >= this.minZoom && (this.mosaic == null || !this.mosaic.select(key).parts().isEmpty())
				&& (this.drawn == null || this.drawn.coverage().test(key));
	}

	/** Whom to credit for a tile on screen. */
	public List<Credit> credits(TileKey key) {
		if (this.mosaic != null) {
			return this.mosaic.select(key).parts().stream().map(TileMosaic.Part::credit).toList();
		}
		return this.attribution.isBlank() ? List.of() : List.of(new Credit(this.attribution, this.shortAttribution));
	}

	/** How many tiles to download at once, if {@code perServer} are fine for one tile server. */
	public int connections(int perServer) {
		return this.mosaic == null && this.drawn == null ? perServer : Math.max(perServer, MAKER_THREADS);
	}

	public URI uri(TileKey key) {
		return URI.create(this.urlTemplate
				.replace("{z}", Integer.toString(key.z()))
				.replace("{x}", Integer.toString(key.x()))
				.replace("{y}", Integer.toString(key.y())));
	}

	/** Host name plus a short hash of the template, e.g. {@code tile.openstreetmap.org-3f2a9c1b}. */
	static String idFor(String urlTemplate) {
		String host;
		try {
			host = URI.create(urlTemplate.replace("{z}", "0").replace("{x}", "0").replace("{y}", "0")).getHost();
		} catch (IllegalArgumentException e) {
			host = null;
		}
		if (host == null) {
			host = "tiles";
		}
		String safeHost = host.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9._-]", "_");
		try {
			byte[] hash = MessageDigest.getInstance("SHA-256").digest(urlTemplate.getBytes(StandardCharsets.UTF_8));
			return safeHost + "-" + HexFormat.of().formatHex(hash, 0, 4);
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}
}
