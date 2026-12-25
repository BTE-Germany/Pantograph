package com.alpsbte.pantograph.tiles.vector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.alpsbte.pantograph.tiles.TileDownloader;
import com.alpsbte.pantograph.tiles.TileKey;
import com.alpsbte.pantograph.tiles.TileMaker;
import com.sun.net.httpserver.HttpServer;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.zip.GZIPOutputStream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class VectorTileMakerTest {

	private static final String STYLE = """
			{"version": 8, "glyphs": "BASE/fonts/{fontstack}/{range}.pbf",
			 "sources": {"map": {"type": "vector", "url": "BASE/tiles.json"}, "other": {"type": "geojson"}},
			 "layers": [
			  {"id": "bg", "type": "background", "paint": {"background-color": "#ffffff"}},
			  {"id": "areas", "type": "fill", "source": "map", "source-layer": "areas", "filter": ["==", "class", "wood"],
			   "paint": {"fill-color": "#00ff00"}},
			  {"id": "hidden", "type": "fill", "source": "map", "source-layer": "areas", "layout": {"visibility": "none"}},
			  {"id": "elsewhere", "type": "fill", "source": "other", "paint": {"fill-color": "#000000"}},
			  {"id": "roads", "type": "line", "source": "map", "source-layer": "roads", "minzoom": 14,
			   "paint": {"line-color": "#0000ff", "line-width": 8}},
			  {"id": "places", "type": "symbol", "source": "map", "source-layer": "places",
			   "layout": {"text-field": "{name}", "text-font": ["Test"], "text-size": 24}, "paint": {"text-color": "#ff0000"}}]}""";

	@TempDir
	private Path folder;
	private HttpServer server;
	private String base;
	private final Map<String, byte[]> files = new ConcurrentHashMap<>();
	private final List<String> requests = new CopyOnWriteArrayList<>();
	private volatile boolean broken = false;

	@BeforeEach
	void start() throws IOException {
		this.server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		this.base = "http://127.0.0.1:" + this.server.getAddress().getPort();
		this.server.createContext("/", exchange -> {
			String path = exchange.getRequestURI().getPath();
			this.requests.add(path);
			byte[] file = this.files.get(path);
			exchange.sendResponseHeaders(this.broken ? 503 : file == null ? 404 : 200, this.broken || file == null ? -1 : file.length);
			if (!this.broken && file != null) {
				exchange.getResponseBody().write(file);
			}
			exchange.close();
		});
		this.server.start();
		this.put("/style.json", STYLE);
		this.put("/tiles.json", "{\"tiles\": [\"BASE/{z}/{x}/{y}.pbf\"], \"maxzoom\": 14}");
		// The left half is a wood, a road runs down the middle, a place is in the middle of the right half.
		this.files.put("/14/100/200.pbf", zipped(new TestTile()
				.layer("areas").feature(3, Map.of("class", "wood"), new int[] {0, 0, 2048, 0, 2048, 4096, 0, 4096})
				.feature(3, Map.of("class", "sand"), new int[] {2048, 0, 4096, 0, 4096, 4096, 2048, 4096})
				.layer("roads").feature(2, Map.of(), new int[] {2048, -64, 2048, 4160})
				.layer("places").feature(1, Map.of("name", "I"), new int[] {3072, 1024})
				.bytes()));
		this.files.put("/fonts/Test/0-255.pbf", font());
	}

	@AfterEach
	void stop() {
		this.server.stop(0);
	}

	private void put(String path, String text) {
		this.files.put(path, text.replace("BASE", this.base).getBytes(StandardCharsets.UTF_8));
	}

	private static byte[] zipped(byte[] data) throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		try (GZIPOutputStream gzip = new GZIPOutputStream(out)) {
			gzip.write(data);
		}
		return out.toByteArray();
	}

	/** A font whose only letter is a block of 10 × 16. */
	private static byte[] font() {
		byte[] field = new byte[16 * 22];
		for (int y = 3; y < 19; y++) {
			for (int x = 3; x < 13; x++) {
				field[y * 16 + x] = (byte) 255;
			}
		}
		ByteArrayOutputStream glyph = new ByteArrayOutputStream();
		int[][] measures = {{1, 'I'}, {3, 10}, {4, 16}, {5, 0}, {6, 2 * 9 - 1}, {7, 10}}; // top: -9
		for (int[] measure : measures) {
			TestTile.varint(glyph, measure[0] << 3);
			TestTile.varint(glyph, measure[1]);
		}
		TestTile.bytes(glyph, 2, field);
		ByteArrayOutputStream stack = new ByteArrayOutputStream();
		TestTile.bytes(stack, 3, glyph.toByteArray());
		ByteArrayOutputStream font = new ByteArrayOutputStream();
		TestTile.bytes(font, 1, stack.toByteArray());
		return font.toByteArray();
	}

	private VectorTileMaker maker() {
		return new VectorTileMaker(this.base + "/style.json", this.folder, HttpClient.newHttpClient(), "Test");
	}

	private static BufferedImage image(TileMaker.Result result) throws IOException {
		return ImageIO.read(new ByteArrayInputStream(result.data()));
	}

	@Test
	void drawsAQuarterOfTheVectorTile() throws Exception {
		// The top left quarter: all wood, with half of the road at its right edge.
		TileMaker.Result left = this.maker().make(new TileKey(15, 200, 400));
		assertTrue(left.complete());
		assertEquals(TilePainter.SIZE, image(left).getWidth());
		assertEquals(0xFF00FF00, image(left).getRGB(100, 100));
		assertEquals(0xFF0000FF, image(left).getRGB(TilePainter.SIZE - 3, 100));
		assertEquals(0xFF00FF00, image(left).getRGB(TilePainter.SIZE - 9, 100));

		// The one next to it: the rest of the road, no sand as the style doesn't draw it, and the text in the middle.
		BufferedImage right = image(this.maker().make(new TileKey(15, 201, 400)));
		assertEquals(0xFF0000FF, right.getRGB(2, 100));
		assertEquals(0xFFFFFFFF, right.getRGB(100, 100));
		assertEquals(0xFFFF0000, right.getRGB(TilePainter.SIZE / 2, TilePainter.SIZE / 2));
	}

	@Test
	void goesDeeperThanTheVectorTiles() throws Exception {
		BufferedImage deep = image(this.maker().make(new TileKey(20, 200 * 32 + 31, 400 * 32)));
		assertEquals(0xFF00FF00, deep.getRGB(100, 100));
		assertEquals(0xFF0000FF, deep.getRGB(TilePainter.SIZE - 3, 100)); // as wide as further out
		assertEquals(0xFF00FF00, deep.getRGB(TilePainter.SIZE - 9, 100));
	}

	@Test
	void labelsReachIntoTheTileNextDoor() throws Exception {
		this.files.put("/14/100/200.pbf", new TestTile().layer("places").feature(1, Map.of("name", "III"), new int[] {4095, 1024}).bytes());
		BufferedImage left = image(this.maker().make(new TileKey(15, 201, 400)));
		BufferedImage right = image(this.maker().make(new TileKey(15, 202, 400)));
		assertEquals(0xFFFF0000, left.getRGB(TilePainter.SIZE - 5, TilePainter.SIZE / 2));
		assertEquals(0xFFFF0000, right.getRGB(4, TilePainter.SIZE / 2));
	}

	@Test
	void leavesOutTextsThatWouldOverlap() throws Exception {
		this.files.put("/14/100/200.pbf", new TestTile().layer("places")
				.feature(1, Map.of("name", "I", "rank", 5), new int[] {1024, 1024})
				.feature(1, Map.of("name", "I", "rank", 1), new int[] {1064, 1024}).bytes());
		BufferedImage image = image(this.maker().make(new TileKey(15, 200, 400)));
		assertEquals(0xFFFF0000, image.getRGB(TilePainter.SIZE / 2 + 7, TilePainter.SIZE / 2)); // the higher ranked
		assertEquals(0xFFFFFFFF, image.getRGB(TilePainter.SIZE / 2 - 5, TilePainter.SIZE / 2));
	}

	@Test
	void openSeaIsBackground() throws Exception {
		TileMaker.Result sea = this.maker().make(new TileKey(15, 0, 0));
		assertTrue(sea.complete());
		assertEquals(0xFFFFFFFF, image(sea).getRGB(5, 5));
	}

	@Test
	void keepsWhatItHasWhileTheServerIsDown() throws Exception {
		assertNotNull(this.maker().make(new TileKey(15, 200, 400)).data());
		this.broken = true;
		this.requests.clear();
		assertNotNull(this.maker().make(new TileKey(15, 200, 400)).data());
		assertEquals(List.of(), this.requests);
		TileMaker.Result unknown = this.maker().make(new TileKey(15, 1000, 1000));
		assertNull(unknown.data());
		assertEquals(TileDownloader.Failure.TEMPORARY, unknown.failure());
	}

	@Test
	void refusesBrokenTiles() {
		assertThrows(IllegalArgumentException.class, () -> new VectorTile(new byte[] {0x1A, 0x7F, 1}));
	}
}
