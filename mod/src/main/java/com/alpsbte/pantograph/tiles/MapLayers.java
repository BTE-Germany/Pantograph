package com.alpsbte.pantograph.tiles;

import com.alpsbte.pantograph.Pantograph;
import com.alpsbte.pantograph.config.PantographConfig;
import java.time.Year;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The layers the map offers: the built-in ones, plus custom layers from the config (a custom layer
 * with a built-in id replaces it).
 */
public final class MapLayers {

	public static final String OSM = "osm";
	public static final String BASEMAP_DE = "basemap-de";
	/** The BTE Germany map's own look, drawn from vector tiles. */
	public static final String BTEG_DARK = "bteg-dark";
	public static final String BTEG_MONO = "bteg-mono";
	public static final String BTE_LIGHT = "bte-light";
	public static final String SENTINEL_2 = "sentinel-2-cloudless";
	public static final String ORTHOPHOTO_DE = "orthophoto-de";

	/** As deep as the map goes: vector maps are drawn at each zoom. */
	private static final int VECTOR_MAX_ZOOM = 24;
	/** Germany with its coast. */
	private static final GeoBounds GERMANY = new GeoBounds(47.2, 5.8, 55.1, 15.1);

	/** Built-in layers. Each source's terms ask for the attribution shown on the map. */
	public static final List<MapLayer> BUILT_IN = builtIn(PantographConfig.VectorMaps.DEFAULT_SERVER);

	private static List<MapLayer> builtIn(String vectorServer) {
		return List.of(
				new MapLayer(OSM, "OpenStreetMap", "openstreetmap.org",
						TileSource.of("https://tile.openstreetmap.org/{z}/{x}/{y}.png", 19, "© OpenStreetMap contributors")
								.withShortAttribution("© OpenStreetMap"),
						null, null),
				// basemap.de, the federal and state survey offices' map, CC BY 4.0. Transparent outside Germany, so
				// OpenStreetMap shows through.
				new MapLayer(BASEMAP_DE, "Map Germany", "basemap.de",
						TileSource.of("https://sgx.geodatenzentrum.de/wmts_basemapde/tile/1.0.0/de_basemapde_web_raster_farbe/default/GLOBAL_WEBMERCATOR/{z}/{y}/{x}.png", 19,
								"© GeoBasis-DE / BKG (" + Year.now().getValue() + ") CC BY 4.0").withShortAttribution("© GeoBasis-DE / BKG"),
						GERMANY, OSM),
				vector(BTEG_DARK, "BTE Germany Dark", vectorServer, "btedarklight"),
				vector(BTEG_MONO, "BTE Germany Mono", vectorServer, "btemonodark"),
				vector(BTE_LIGHT, "BTE Light", vectorServer, "bteextralight"),
				// EOX Sentinel-2 cloudless: global, CC BY-NC-SA 4.0. 10 m per pixel, so zoom 14 is the
				// native resolution; EOX serves deeper zooms only upscaled, so they are scaled up locally instead.
				new MapLayer(SENTINEL_2, "Satellite", "Sentinel-2 cloudless (10 m)",
						TileSource.of("https://tiles.maps.eox.at/wmts/1.0.0/s2cloudless-2025_3857/default/g/{z}/{y}/{x}.jpg", 14,
								"Sentinel-2 cloudless 2025 by EOX IT Services GmbH (Contains modified Copernicus Sentinel data 2025)")
								.withShortAttribution("Sentinel-2 cloudless by EOX"),
						null, null),
				// The 16 states' orthophotos as one layer. Further out than zoom 11 a tile would need half of the services at
				// once, and some draw nothing there.
				new MapLayer(ORTHOPHOTO_DE, "Orthophoto Germany", "Survey offices of the 16 states",
						TileSource.of(GermanOrthophotos.mosaic(), "german-orthophotos", 11, 20).withWhiteTileAsMissing(true),
						GERMANY, SENTINEL_2));
	}

	private static MapLayer vector(String id, String name, String server, String style) {
		return new MapLayer(id, name, "Vector map, OpenStreetMap data",
				TileSource.ofStyle(server + "/styles/" + style + "/style.json", VECTOR_MAX_ZOOM,
						"© BuildTheEarth Germany e.V. © MapTiler © OpenStreetMap contributors")
						.withShortAttribution("© BTE Germany © MapTiler © OpenStreetMap"),
				null, null);
	}

	private final Map<String, MapLayer> layers;

	private MapLayers(Map<String, MapLayer> layers) {
		this.layers = layers;
	}

	public static MapLayers from(PantographConfig config) {
		Map<String, MapLayer> layers = new LinkedHashMap<>();
		for (MapLayer layer : builtIn(config.vectorMaps.server)) {
			layers.put(layer.id(), layer);
		}
		for (PantographConfig.CustomLayer custom : config.customLayers) {
			if (custom.id == null || custom.id.isBlank() || (isBlank(custom.url) && isBlank(custom.style))) {
				Pantograph.LOGGER.warn("Ignoring custom layer without id, or without url and style");
				continue;
			}
			GeoBounds bounds = custom.bounds == null || custom.bounds.length != 4 ? null
					: new GeoBounds(custom.bounds[0], custom.bounds[1], custom.bounds[2], custom.bounds[3]);
			layers.put(custom.id, new MapLayer(custom.id, custom.name == null ? custom.id : custom.name,
					custom.description == null ? "" : custom.description,
					source(custom)
							.withWhiteAsNoData(custom.whiteIsNoData).withShortAttribution(custom.shortAttribution)
							.withWhiteTileAsMissing(custom.whiteTileIsMissing),
					bounds, custom.fallback));
		}
		return new MapLayers(layers);
	}

	private static TileSource source(PantographConfig.CustomLayer custom) {
		String attribution = custom.attribution == null ? "" : custom.attribution;
		return isBlank(custom.url) ? TileSource.ofStyle(custom.style, VECTOR_MAX_ZOOM, attribution)
				: TileSource.of(custom.url, Math.clamp(custom.maxZoom, 0, 22), attribution);
	}

	private static boolean isBlank(String text) {
		return text == null || text.isBlank();
	}

	public List<MapLayer> all() {
		return new ArrayList<>(this.layers.values());
	}

	/** The layer with this id, or OpenStreetMap if there is none. */
	public MapLayer get(String id) {
		MapLayer layer = id == null ? null : this.layers.get(id);
		return layer != null ? layer : this.layers.get(OSM);
	}

	/** The fallback of a layer, or null if it has none (or it doesn't exist). */
	public MapLayer fallbackOf(MapLayer layer) {
		if (layer.fallback() == null || layer.fallback().equals(layer.id())) {
			return null;
		}
		return this.layers.get(layer.fallback());
	}
}
