package com.alpsbte.pantograph.tiles.vector;

import com.alpsbte.pantograph.Pantograph;
import com.alpsbte.pantograph.tiles.TileDownloader;
import com.alpsbte.pantograph.tiles.TileKey;
import com.alpsbte.pantograph.tiles.TileMaker;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.ref.SoftReference;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.imageio.ImageIO;

/**
 * Draws the tiles of a MapLibre style from vector tiles, so the map stays sharp however deep it is zoomed in. Blocks the
 * calling thread; thread-safe.
 */
public final class VectorTileMaker implements TileMaker {

	/** Changes with how tiles are drawn, so those drawn before aren't used anymore. */
	public static final int VERSION = 1;

	/** Drawn again after this, so changes to the style show. */
	private static final Duration DRAWN_TTL = Duration.ofDays(7);
	private static final Duration STYLE_TTL = Duration.ofHours(12);
	private static final Duration DATA_TTL = Duration.ofDays(30);
	/** Decoded vector tiles kept for the map tiles around, if there is enough memory. */
	private static final int MAX_DECODED = 32;

	/** A style with everything that belongs to it. */
	private record Loaded(MapStyle style, String tiles, int maxZoom, Glyphs glyphs, Icons icons, long until) {}

	private final String styleUrl;
	private final RemoteFiles files;
	private Loaded loaded;
	/** Guarded by itself; the last used at the end. */
	private final Map<TileKey, SoftReference<VectorTile>> decoded = new LinkedHashMap<>(16, 0.75f, true) {
		@Override
		protected boolean removeEldestEntry(Map.Entry<TileKey, SoftReference<VectorTile>> eldest) {
			return this.size() > MAX_DECODED;
		}
	};
	/** One per vector tile being loaded, so others that need it wait for it. */
	private final Map<TileKey, Object> loading = new HashMap<>();

	/** @param folder where to keep the style, vector tiles and fonts; styles can share it */
	public VectorTileMaker(String styleUrl, Path folder, HttpClient http, String userAgent) {
		this.styleUrl = styleUrl;
		this.files = new RemoteFiles(folder, http, userAgent);
	}

	@Override
	public Duration ttl() {
		return DRAWN_TTL;
	}

	@Override
	public Result make(TileKey key) throws InterruptedException {
		try {
			Loaded style = this.style();
			TileKey dataKey = key.ancestor(key.z() - Math.min(style.maxZoom(), (int) TilePainter.styleZoom(key)));
			VectorTile data = this.data(style, dataKey);
			BufferedImage image = TilePainter.paint(style.style(), key, dataKey, data);
			boolean complete = true;
			try {
				LabelPainter.paint(image, style.style(), style.glyphs(), style.icons(), key, this.around(style, key, dataKey, data));
			} catch (IOException e) {
				// The map without its texts is better than none.
				Pantograph.LOGGER.debug("Tile {} is without texts: {}", key, e.toString());
				complete = false;
			}
			ByteArrayOutputStream png = new ByteArrayOutputStream();
			ImageIO.write(image, "png", png);
			return new Result(png.toByteArray(), complete, null);
		} catch (IOException e) {
			Pantograph.LOGGER.debug("Tile {} can't be drawn for now: {}", key, e.toString());
			return new Result(null, false, TileDownloader.Failure.TEMPORARY);
		} catch (RuntimeException e) {
			Pantograph.LOGGER.warn("Tile {} of {} can't be drawn", key, this.styleUrl, e);
			return new Result(null, false, TileDownloader.Failure.UNUSABLE);
		}
	}

	private synchronized Loaded style() throws IOException, InterruptedException {
		if (this.loaded != null && System.currentTimeMillis() < this.loaded.until()) {
			return this.loaded;
		}
		byte[] json = this.files.get(this.styleUrl, STYLE_TTL);
		if (json == null) {
			throw new IOException("There is no style at " + this.styleUrl);
		}
		try {
			MapStyle style = MapStyle.parse(new String(json, StandardCharsets.UTF_8));
			String tiles = style.tiles();
			int maxZoom = style.maxZoom();
			if (tiles == null) {
				byte[] description = style.tilesUrl() == null ? null : this.files.get(style.tilesUrl(), STYLE_TTL);
				if (description == null) {
					throw new IOException("The style's vector tiles aren't described");
				}
				JsonObject tileJson = JsonParser.parseString(new String(description, StandardCharsets.UTF_8)).getAsJsonObject();
				tiles = tileJson.getAsJsonArray("tiles").get(0).getAsString();
				maxZoom = (int) MapStyle.number(tileJson, "maxzoom", 14);
			}
			this.loaded = new Loaded(style, tiles, maxZoom, new Glyphs(style.glyphs(), this.files), new Icons(style.sprites(), this.files),
					System.currentTimeMillis() + STYLE_TTL.toMillis());
			return this.loaded;
		} catch (RuntimeException e) {
			throw new IOException("The style at " + this.styleUrl + " can't be read", e);
		}
	}

	/** The vector tiles whose labels may reach into a tile or keep others away from it. */
	private Map<TileKey, VectorTile> around(Loaded style, TileKey key, TileKey dataKey, VectorTile data) throws IOException, InterruptedException {
		Map<TileKey, VectorTile> around = new LinkedHashMap<>();
		around.put(dataKey, data);
		TilePainter.Placement place = TilePainter.Placement.of(dataKey, key);
		int perSide = 1 << dataKey.z();
		for (int dy = -1; dy <= 1; dy++) {
			for (int dx = -1; dx <= 1; dx++) {
				double left = place.left() + dx * place.size();
				double top = place.top() + dy * place.size();
				boolean near = left < TilePainter.SIZE + LabelPainter.MARGIN && left + place.size() > -LabelPainter.MARGIN
						&& top < TilePainter.SIZE + LabelPainter.MARGIN && top + place.size() > -LabelPainter.MARGIN;
				int x = dataKey.x() + dx;
				int y = dataKey.y() + dy;
				if (near && (dx != 0 || dy != 0) && x >= 0 && y >= 0 && x < perSide && y < perSide) {
					TileKey neighbour = new TileKey(dataKey.z(), x, y);
					around.put(neighbour, this.data(style, neighbour));
				}
			}
		}
		return around;
	}

	private VectorTile data(Loaded style, TileKey key) throws IOException, InterruptedException {
		Object lock;
		synchronized (this.loading) {
			lock = this.loading.computeIfAbsent(key, any -> new Object());
		}
		try {
			synchronized (lock) {
				synchronized (this.decoded) {
					SoftReference<VectorTile> kept = this.decoded.get(key);
					VectorTile tile = kept == null ? null : kept.get();
					if (tile != null) {
						return tile;
					}
				}
				byte[] data = this.files.get(style.tiles().replace("{z}", Integer.toString(key.z())).replace("{x}", Integer.toString(key.x()))
						.replace("{y}", Integer.toString(key.y())), DATA_TTL);
				VectorTile tile = data == null ? VectorTile.EMPTY : new VectorTile(data);
				synchronized (this.decoded) {
					this.decoded.put(key, new SoftReference<>(tile));
				}
				return tile;
			}
		} finally {
			synchronized (this.loading) {
				this.loading.remove(key);
			}
		}
	}
}
