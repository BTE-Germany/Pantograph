package com.alpsbte.pantograph.config;

import com.alpsbte.pantograph.Pantograph;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * {@code config/pantograph.json}. Read once at startup; missing keys get their defaults and the file
 * is written back, so new options show up in existing files.
 */
public final class PantographConfig {

	/** Id of the selected map layer (see MapLayers for the built-in ones). */
	public String layer = "osm";
	public Downloads downloads = new Downloads();
	public MapSettings map = new MapSettings();
	public Minimap minimap = new Minimap();
	public Players players = new Players();
	public Grid grid = new Grid();
	public Selection selection = new Selection();
	public JourneyMap journeyMap = new JourneyMap();
	public Browser browser = new Browser();
	public Projection projection = new Projection();
	public VectorMaps vectorMaps = new VectorMaps();
	public BteGermany bteGermany = new BteGermany();
	/** Extra layers. A custom layer with a built-in id replaces the built-in one. */
	public List<CustomLayer> customLayers = new ArrayList<>();

	public static final class Downloads {
		/** Parallel downloads per tile server. The OSM tile policy asks for at most 2. */
		public int maxConcurrentDownloads = 2;
	}

	public static final class VectorMaps {
		public static final String DEFAULT_SERVER = "https://tiles.dachstein.cloud";

		/** Where the vector maps' styles and tiles come from (a TileServer GL). */
		public String server = DEFAULT_SERVER;
	}

	/** The regions of BTE Germany's map. */
	public static final class BteGermany {
		public static final String DEFAULT_URL = "https://map.bte-germany.de";
		public static final int MIN_REFRESH_SECONDS = 15;
		public static final String DEFAULT_WORLD_URL = "https://api.buildtheearth.net/api/v1";
		public static final String DEFAULT_WORLD_PROVIDER = "buildtheearth";

		/** Show the regions on the map (and ask the website for them). */
		public boolean show = true;
		/** Show those of the other build teams outside of Germany, too (from buildtheearth.net). */
		public boolean world = true;
		/** Tint the regions, not only outline them. */
		public boolean fill = true;
		public boolean onMinimap = true;
		/** The website; its API is under /api/mod. */
		public String url = DEFAULT_URL;
		/** Keycloak realm and client to log in with, instead of those the website names. For development. */
		public String issuer = "";
		public String clientId = "";
		/** How often to look for changes while the regions are shown. */
		public int refreshSeconds = 120;
		/** API of buildtheearth.net, and what Keycloak calls it as an identity provider. */
		public String worldUrl = DEFAULT_WORLD_URL;
		public String worldProvider = DEFAULT_WORLD_PROVIDER;
	}

	public static final class CustomLayer {
		public String id;
		public String name;
		/** Second line in the layer list, e.g. the source. */
		public String description;
		/** Short credit for the minimap; the full attribution if not set. */
		public String shortAttribution;
		/** Tile URL with {z}, {x} and {y}. Raster XYZ tiles, 256 px, Web Mercator. */
		public String url;
		/** Instead of {@code url}: URL of a MapLibre style, drawn from its vector tiles. */
		public String style;
		public int maxZoom = 19;
		/** Shown on the map at all times. Set it to what the tile server requires. */
		public String attribution = "";
		/** Optional coverage, [minLat, minLon, maxLat, maxLon]. No tiles are requested outside it. */
		public double[] bounds;
		/** Optional id of a layer drawn where this one has no imagery (outside the bounds, missing tiles). */
		public String fallback;
		/** Whether near-white pixels mean "no imagery" and let the fallback show through. */
		public boolean whiteIsNoData;
		/** Whether a completely white tile means "no tile here" (white inside a tile stays). */
		public boolean whiteTileIsMissing;
	}

	/** Screen corner the minimap sits in. */
	public enum Corner {
		TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT;

		public boolean top() {
			return this == TOP_LEFT || this == TOP_RIGHT;
		}

		public boolean left() {
			return this == TOP_LEFT || this == BOTTOM_LEFT;
		}
	}

	public static final class Minimap {
		public static final int MIN_SIZE = 64;
		public static final int MAX_SIZE = 256;
		public static final double MIN_ZOOM = 8;

		public boolean enabled = true;
		public Corner corner = Corner.TOP_LEFT;
		/** Side length in GUI pixels. */
		public int size = 112;
		public double zoom = 16;
		/** Turn the map so the direction you face is up, instead of north. */
		public boolean rotate = false;
		/** Show your coordinates next to the minimap. */
		public boolean showCoordinates = false;
		/**
		 * Show the real-world direction you face below the minimap. Minecraft's north isn't true north
		 * in the BTE projection, and the difference changes from region to region.
		 */
		public boolean showDirection = false;
	}

	/** The WorldEdit selection on the map (sent by the server plugin). */
	public static final class Selection {
		public enum Color {
			ORANGE(0xFF9A1F),
			RED(0xFF3B3B),
			YELLOW(0xFFE030),
			GREEN(0x40E040),
			CYAN(0x30E0FF),
			MAGENTA(0xFF50F0),
			WHITE(0xFFFFFF);

			private final int rgb;

			Color(int rgb) {
				this.rgb = rgb;
			}

			public int rgb() {
				return this.rgb;
			}
		}

		public boolean show = true;
		public Color color = Color.ORANGE;
		/** Tint the selected area, not only outline it. */
		public boolean fill = true;
		public boolean onMinimap = true;
	}

	public static final class Grid {
		public static final int MIN_OPACITY = 10;
		public static final int MAX_OPACITY = 100;
		public static final int MAX_LINE_WIDTH = 3;

		public enum Type {
			/** Chunk lines (every 16 blocks). */
			CHUNKS,
			/** Block lines, chunk lines stronger. */
			BLOCKS
		}

		public enum Color {
			/** A light line with dark edges: visible on maps and imagery. */
			CONTRAST(0xFFFFFF),
			WHITE(0xFFFFFF),
			BLACK(0x000000),
			RED(0xE03030),
			YELLOW(0xFFD820),
			CYAN(0x20D8FF);

			private final int rgb;

			Color(int rgb) {
				this.rgb = rgb;
			}

			public int rgb() {
				return this.rgb;
			}
		}

		public boolean show = false;
		public Type type = Type.CHUNKS;
		public Color color = Color.CONTRAST;
		/** Percent. */
		public int opacity = 60;
		/** Screen pixels. */
		public int lineWidth = 1;
		public boolean onMinimap = false;
	}

	/** JourneyMap's map drawn over the map layer (only with JourneyMap installed). */
	public static final class JourneyMap {
		public static final int MIN_OPACITY = 10;
		public static final int MAX_OPACITY = 100;

		/** JourneyMap's map types that it saves as images, with their folder names. */
		public enum MapType {
			DAY,
			NIGHT,
			TOPO,
			BIOME;

			/** JourneyMap's folder of this map type: its name in lower case. */
			public String folder() {
				return this.name().toLowerCase(Locale.ROOT);
			}
		}

		public boolean show = false;
		public MapType type = MapType.DAY;
		/** Percent. */
		public int opacity = 80;
		public boolean onMinimap = false;
	}

	/** The local bridge the browser extension talks to. */
	public static final class Browser {
		public static final int DEFAULT_PORT = 47480;

		/** Listen for the browser extension on the loopback address. */
		public boolean enabled = true;
		/** Must match the port set in the extension's options. */
		public int port = DEFAULT_PORT;
	}

	public static final class Players {
		public static final int MIN_HEAD_SIZE = 8;
		public static final int MAX_HEAD_SIZE = 24;

		public enum NamePosition {
			BELOW,
			ABOVE
		}

		/** Show the other players on the map (and ask the server for their positions). */
		public boolean show = true;
		/** Their names below (or above) their heads on the full map. */
		public boolean showNames = true;
		/** Where the names are, relative to the heads. */
		public NamePosition namePosition = NamePosition.BELOW;
		/** Names as in the player list (tab), with the server's rank prefix and colours, instead of the plain account name. */
		public boolean displayNames = false;
		/** Also on the minimap (smaller, without names). */
		public boolean onMinimap = true;
		/** Head size on the full map in GUI pixels; rounded to whole screen pixels per skin pixel. */
		public int headSize = 12;
	}

	public static final class MapSettings {
		/** Zoom the map opens at. */
		public double defaultZoom = 16;
		/** Deepest zoom, past the tile server's maxZoom (tiles get scaled up). */
		public double maxZoom = 21;
		/** Tile textures kept in memory per layer (256 KiB of RAM and of video memory each). */
		public int maxLoadedTiles = 256;
	}

	public static final class Projection {
		/**
		 * Offset used on every server, if set. Mirrors TerraPlusMinus' terrain_offset.x / terrain_offset.z.
		 * Takes precedence over {@link #servers}.
		 */
		public Offset override = null;
		/** Offset per server address, as typed in the server list (e.g. "play.example.net"). */
		public Map<String, Offset> servers = new LinkedHashMap<>();
	}

	public static final class Offset {
		public double x;
		public double z;

		public Offset() {}

		public Offset(double x, double z) {
			this.x = x;
			this.z = z;
		}
	}

	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().serializeNulls().create();

	public static PantographConfig load(Path file) {
		PantographConfig config = null;
		if (Files.isRegularFile(file)) {
			try (Reader reader = Files.newBufferedReader(file)) {
				config = GSON.fromJson(reader, PantographConfig.class);
			} catch (IOException | JsonParseException e) {
				Pantograph.LOGGER.error("Could not read {}, using defaults (the file is left untouched)", file, e);
				PantographConfig defaults = new PantographConfig();
				defaults.sanitize();
				return defaults;
			}
		}
		if (config == null) {
			config = new PantographConfig();
		}
		config.sanitize();
		config.save(file);
		return config;
	}

	public void save(Path file) {
		try {
			Files.createDirectories(file.getParent());
			try (Writer writer = Files.newBufferedWriter(file)) {
				GSON.toJson(this, writer);
			}
		} catch (IOException e) {
			Pantograph.LOGGER.warn("Could not write {}", file, e);
		}
	}

	/** The address of a server without a slash at the end, or {@code fallback} if it isn't one. */
	public static String webAddress(String url, String fallback) {
		String address = url == null ? "" : url.strip().replaceAll("/+$", "");
		try {
			URI uri = URI.create(address);
			boolean web = "https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme());
			return web && uri.getHost() != null && uri.getQuery() == null && uri.getFragment() == null && uri.getUserInfo() == null ? address : fallback;
		} catch (IllegalArgumentException e) {
			return fallback;
		}
	}

	/** Fills in sections that are missing from the file and clamps values to sane ranges. */
	private void sanitize() {
		if (this.layer == null || this.layer.isBlank()) this.layer = "osm";
		if (this.downloads == null) this.downloads = new Downloads();
		if (this.customLayers == null) this.customLayers = new ArrayList<>();
		if (this.map == null) this.map = new MapSettings();
		if (this.projection == null) this.projection = new Projection();
		if (this.projection.servers == null) this.projection.servers = new LinkedHashMap<>();

		if (this.vectorMaps == null) this.vectorMaps = new VectorMaps();
		this.vectorMaps.server = webAddress(this.vectorMaps.server, VectorMaps.DEFAULT_SERVER);

		if (this.bteGermany == null) this.bteGermany = new BteGermany();
		this.bteGermany.url = webAddress(this.bteGermany.url, BteGermany.DEFAULT_URL);
		this.bteGermany.issuer = webAddress(this.bteGermany.issuer, "");
		this.bteGermany.worldUrl = webAddress(this.bteGermany.worldUrl, BteGermany.DEFAULT_WORLD_URL);
		this.bteGermany.worldProvider = this.bteGermany.worldProvider == null || this.bteGermany.worldProvider.isBlank()
				? BteGermany.DEFAULT_WORLD_PROVIDER : this.bteGermany.worldProvider.strip();
		this.bteGermany.clientId = this.bteGermany.clientId == null ? "" : this.bteGermany.clientId.strip();
		this.bteGermany.refreshSeconds = Math.clamp(this.bteGermany.refreshSeconds, BteGermany.MIN_REFRESH_SECONDS, 3600);

		this.downloads.maxConcurrentDownloads = Math.clamp(this.downloads.maxConcurrentDownloads, 1, 8);
		this.customLayers.removeIf(java.util.Objects::isNull);

		this.map.maxZoom = Math.clamp(this.map.maxZoom, 2, 24);
		this.map.defaultZoom = Math.clamp(this.map.defaultZoom, 0, this.map.maxZoom);
		this.map.maxLoadedTiles = Math.clamp(this.map.maxLoadedTiles, 64, 4096);

		if (this.grid == null) this.grid = new Grid();
		if (this.grid.type == null) this.grid.type = Grid.Type.CHUNKS;
		if (this.grid.color == null) this.grid.color = Grid.Color.CONTRAST;
		this.grid.opacity = Math.clamp(this.grid.opacity, Grid.MIN_OPACITY, Grid.MAX_OPACITY);
		this.grid.lineWidth = Math.clamp(this.grid.lineWidth, 1, Grid.MAX_LINE_WIDTH);

		if (this.journeyMap == null) this.journeyMap = new JourneyMap();
		if (this.journeyMap.type == null) this.journeyMap.type = JourneyMap.MapType.DAY;
		this.journeyMap.opacity = Math.clamp(this.journeyMap.opacity, JourneyMap.MIN_OPACITY, JourneyMap.MAX_OPACITY);

		if (this.browser == null) this.browser = new Browser();
		if (this.browser.port < 1024 || this.browser.port > 65535) this.browser.port = Browser.DEFAULT_PORT;

		if (this.players == null) this.players = new Players();
		if (this.players.namePosition == null) this.players.namePosition = Players.NamePosition.BELOW;
		this.players.headSize = Math.clamp(this.players.headSize, Players.MIN_HEAD_SIZE, Players.MAX_HEAD_SIZE);

		if (this.minimap == null) this.minimap = new Minimap();
		if (this.minimap.corner == null) this.minimap.corner = Corner.TOP_LEFT;
		this.minimap.size = Math.clamp(this.minimap.size, Minimap.MIN_SIZE, Minimap.MAX_SIZE);
		this.minimap.zoom = Math.clamp(this.minimap.zoom, Minimap.MIN_ZOOM, this.map.maxZoom);
	}
}
