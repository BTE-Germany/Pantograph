package com.alpsbte.pantograph.tiles;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.alpsbte.pantograph.config.PantographConfig;
import com.alpsbte.pantograph.map.MapView;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class MapLayersTest {

	private static final MapLayers DEFAULTS = MapLayers.from(new PantographConfig());
	private static final TileKey BERLIN = tileAt(52.5163, 13.3777, 16);

	@Test
	void tileBounds() {
		// Stephansplatz, Vienna at zoom 16.
		GeoBounds tile = GeoBounds.ofTile(new TileKey(16, 35748, 22724));
		assertTrue(tile.minLat() < 48.2082 && 48.2082 < tile.maxLat());
		assertTrue(tile.minLon() < 16.3738 && 16.3738 < tile.maxLon());
		assertEquals(360.0 / (1 << 16), tile.maxLon() - tile.minLon(), 1e-9);

		GeoBounds world = GeoBounds.ofTile(new TileKey(0, 0, 0));
		assertEquals(-180, world.minLon(), 1e-9);
		assertEquals(85.0511287798066, world.maxLat(), 1e-9);
	}

	@Test
	void germanMapCoverage() {
		MapLayer germany = DEFAULTS.get(MapLayers.BASEMAP_DE);
		assertTrue(germany.covers(BERLIN));
		// Zoom 2 tile with all of Europe: touches Germany.
		assertTrue(germany.covers(new TileKey(2, 2, 1)));
		TileKey newYork = new TileKey(12, 1206, 1539);
		assertFalse(germany.covers(newYork));
		assertTrue(DEFAULTS.get(MapLayers.SENTINEL_2).covers(newYork));
		assertEquals(MapLayers.OSM, DEFAULTS.fallbackOf(germany).id());
		assertNull(DEFAULTS.fallbackOf(DEFAULTS.get(MapLayers.OSM)));
	}

	@Test
	void orthophotoCoverage() {
		MapLayer orthophoto = DEFAULTS.get(MapLayers.ORTHOPHOTO_DE);
		assertEquals(MapLayers.SENTINEL_2, DEFAULTS.fallbackOf(orthophoto).id());
		assertTrue(orthophoto.covers(BERLIN));
		assertFalse(orthophoto.covers(tileAt(48.2082, 16.3738, 16)), "Vienna");
		assertFalse(orthophoto.covers(tileAt(47.8, 13.05, 16)), "Salzburg: in the rectangle around Germany, but not in Germany");
		assertFalse(orthophoto.covers(BERLIN.ancestor(6)), "further out than the services go");
		assertTrue(orthophoto.covers(BERLIN.ancestor(5)));
	}

	@Test
	void everyStateHasItsOwnService() {
		Map<String, TileKey> capitals = Map.ofEntries(
				Map.entry("BW", tileAt(48.7758, 9.1829, 16)), Map.entry("BY", tileAt(48.1374, 11.5755, 16)), Map.entry("BE", BERLIN),
				Map.entry("BB", tileAt(52.4009, 13.0591, 16)), Map.entry("HB", tileAt(53.0758, 8.8072, 16)), Map.entry("HH", tileAt(53.5503, 9.9928, 16)),
				Map.entry("HE", tileAt(50.0782, 8.2398, 16)), Map.entry("MV", tileAt(53.6288, 11.4148, 16)), Map.entry("NI", tileAt(52.3744, 9.7386, 16)),
				Map.entry("NW", tileAt(51.2277, 6.7735, 16)), Map.entry("RP", tileAt(49.97, 8.2, 16)), Map.entry("SL", tileAt(49.2354, 6.9965, 16)),
				Map.entry("SN", tileAt(51.0519, 13.7415, 16)), Map.entry("ST", tileAt(52.12, 11.60, 16)), Map.entry("SH", tileAt(54.3233, 10.1394, 16)),
				Map.entry("TH", tileAt(50.9787, 11.0328, 16)));
		TileMosaic mosaic = DEFAULTS.get(MapLayers.ORTHOPHOTO_DE).source().mosaic();
		assertEquals(16, mosaic.parts().size());
		capitals.forEach((state, tile) -> {
			TileMosaic.Selection selection = mosaic.select(tile);
			assertEquals(List.of(state), selection.parts().stream().map(TileMosaic.Part::id).toList());
			assertTrue(selection.whole(), state);
		});
		assertEquals("HB", mosaic.select(tileAt(53.5396, 8.5809, 16)).parts().getFirst().id(), "Bremerhaven");
	}

	@Test
	void tilesAtABorderNeedBothStates() {
		TileSource source = DEFAULTS.get(MapLayers.ORTHOPHOTO_DE).source();
		// Mainz and Wiesbaden, on both sides of the Rhine; the middle of the tile is in Mainz.
		TileKey rhine = tileAt(50.005, 8.27, 12);
		TileMosaic.Selection selection = source.mosaic().select(rhine);
		assertFalse(selection.whole());
		assertEquals(Set.of("RP", "HE"), selection.parts().stream().map(TileMosaic.Part::id).collect(Collectors.toSet()));
		GeoBounds bounds = GeoBounds.ofTile(rhine);
		assertTrue(selection.parts().getFirst().area().contains((bounds.minLat() + bounds.maxLat()) / 2, (bounds.minLon() + bounds.maxLon()) / 2),
				"the state in the middle first");
		assertEquals(2, source.credits(rhine).size());
		assertEquals(1, source.credits(BERLIN).size());
		assertEquals(List.of(), source.credits(tileAt(48.2082, 16.3738, 16)));
	}

	@Test
	void mapServiceRequests() {
		TileMosaic mosaic = DEFAULTS.get(MapLayers.ORTHOPHOTO_DE).source().mosaic();
		String uri = mosaic.select(BERLIN).parts().getFirst().uri(BERLIN, false).toString();
		assertTrue(uri.startsWith("https://gdi.berlin.de/services/wms/truedop_2024?SERVICE=WMS&"), uri);
		assertTrue(uri.endsWith("&FORMAT=image/jpeg"), uri);
		String[] box = uri.replaceAll(".*BBOX=([^&]*)&.*", "$1").split(",");
		assertEquals(40075016.685578488 / (1 << 16), Double.parseDouble(box[2]) - Double.parseDouble(box[0]), 1e-3);
		assertEquals(40075016.685578488 / (1 << 16), Double.parseDouble(box[3]) - Double.parseDouble(box[1]), 1e-3);
		TileMosaic.Part bremen = mosaic.select(tileAt(53.0758, 8.8072, 16)).parts().getFirst();
		assertTrue(bremen.uri(BERLIN, true).toString().contains("&STYLES=,&"), "a style for each of the two layers");
		assertTrue(bremen.uri(BERLIN, true).toString().contains("&FORMAT=image/png&TRANSPARENT=TRUE"));
	}

	@Test
	void areasWithHoles() {
		GeoArea area = new GeoArea(List.of(new double[] {0, 0, 10, 0, 10, 10, 0, 10}, new double[] {4, 4, 6, 4, 6, 6, 4, 6}));
		assertTrue(area.contains(2, 2));
		assertFalse(area.contains(5, 5));
		assertFalse(area.contains(11, 5));
		assertEquals(GeoArea.Relation.INSIDE, area.relation(new GeoBounds(1, 1, 2, 2)));
		assertEquals(GeoArea.Relation.OUTSIDE, area.relation(new GeoBounds(4.5, 4.5, 5.5, 5.5)), "in the hole");
		assertEquals(GeoArea.Relation.BORDER, area.relation(new GeoBounds(3, 3, 7, 7)), "around the hole");
		assertEquals(GeoArea.Relation.BORDER, area.relation(new GeoBounds(-1, -1, 11, 11)), "around everything");
		assertEquals(GeoArea.Relation.BORDER, area.relation(new GeoBounds(9, 2, 11, 3)), "crossed without a corner in it");
		assertEquals(GeoArea.Relation.OUTSIDE, area.relation(new GeoBounds(12, 2, 13, 3)));
	}

	private static TileKey tileAt(double lat, double lon, int zoom) {
		int n = TileKey.tilesPerSide(zoom);
		return new TileKey(zoom, (int) (MapView.mercatorX(lon) * n), (int) (MapView.mercatorY(lat) * n));
	}

	@Test
	void noDataWhite() {
		assertTrue(TileDownloader.isNoDataWhite(0xFFFFFFFF));
		assertTrue(TileDownloader.isNoDataWhite(0xFFF8FAF5), "JPEG noise around white");
		assertFalse(TileDownloader.isNoDataWhite(0xFFE8E8E8), "light grey roof");
		assertFalse(TileDownloader.isNoDataWhite(0xFFFFFFC0), "bright but tinted");
		assertFalse(DEFAULTS.get(MapLayers.SENTINEL_2).source().whiteIsNoData());
	}

	@Test
	void blankAndTransparentTiles() {
		int white = 0xFFFFFFFF;
		int noisyWhite = 0xFFF9FBF7;
		int glacier = 0xFFE6F4FA;
		int clear = 0x00FFFFFF;
		assertTrue(TileDownloader.isBlankWhite(4, 4, (x, y) -> (x + y) % 2 == 0 ? white : noisyWhite));
		assertFalse(TileDownloader.isBlankWhite(4, 4, (x, y) -> x == 3 && y == 3 ? glacier : white), "one coloured pixel is content");
		assertFalse(TileDownloader.isBlankWhite(4, 4, (x, y) -> clear), "transparent isn't white");

		assertTrue(TileDownloader.hasTransparency(4, 4, (x, y) -> x == 0 ? clear : white));
		assertFalse(TileDownloader.hasTransparency(4, 4, (x, y) -> glacier));
	}

	@Test
	void unknownLayerIsOsm() {
		assertEquals(MapLayers.OSM, DEFAULTS.get("removed-layer").id());
		assertEquals(MapLayers.OSM, DEFAULTS.get(null).id());
	}

	@Test
	void customLayersAddAndReplace() {
		PantographConfig config = new PantographConfig();
		PantographConfig.CustomLayer topo = new PantographConfig.CustomLayer();
		topo.id = "topo";
		topo.name = "Topo";
		topo.url = "https://example.org/{z}/{x}/{y}.png";
		topo.bounds = new double[] {45, 5, 48, 11};
		topo.fallback = MapLayers.OSM;
		PantographConfig.CustomLayer osm = new PantographConfig.CustomLayer();
		osm.id = MapLayers.OSM;
		osm.url = "https://tiles.example.org/{z}/{x}/{y}.png";
		PantographConfig.CustomLayer broken = new PantographConfig.CustomLayer();
		broken.id = "broken";
		config.customLayers.add(topo);
		config.customLayers.add(osm);
		config.customLayers.add(broken);

		MapLayers layers = MapLayers.from(config);
		assertEquals(MapLayers.BUILT_IN.size() + 1, layers.all().size(), "built-in + topo, OSM replaced, broken ignored");
		assertEquals(new GeoBounds(45, 5, 48, 11), layers.get("topo").bounds());
		assertEquals("https://tiles.example.org/{z}/{x}/{y}.png", layers.get(MapLayers.OSM).source().urlTemplate());
		assertEquals(MapLayers.OSM, layers.all().getFirst().id(), "a replaced layer keeps its place");
	}
}
