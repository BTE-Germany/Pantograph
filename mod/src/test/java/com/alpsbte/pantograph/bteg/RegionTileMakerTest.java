package com.alpsbte.pantograph.bteg;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.alpsbte.pantograph.projection.GeoPos;
import com.alpsbte.pantograph.tiles.TileKey;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.List;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

class RegionTileMakerTest {

	/** The whole of tile 1/1/0 and more: the north east of the world, from 0 to 60° N. */
	private static final Region BIG = Region.of("big", "default", true, null,
			List.of(new GeoPos(0, 10), new GeoPos(0, 170), new GeoPos(60, 170), new GeoPos(60, 10)));

	private static BufferedImage draw(TileKey key, boolean fill, Region... regions) throws IOException {
		RegionTileMaker.Result result = new RegionTileMaker(() -> List.of(regions), () -> fill).make(key);
		assertFalse(result.complete(), "not to be kept on disk");
		return ImageIO.read(new ByteArrayInputStream(result.data()));
	}

	@Test
	void fillsAndOutlines() throws IOException {
		TileKey key = new TileKey(1, 1, 0);
		BufferedImage filled = draw(key, true, BIG);
		int middle = filled.getRGB(192, 330);
		assertEquals(0x22C55E, middle & 0xFFFFFF, 0x030303);
		assertEquals(0x48, middle >>> 24);
		assertEquals(0, filled.getRGB(192, 20) >>> 24, "north of it");
		assertEquals(0, draw(key, false, BIG).getRGB(192, 330) >>> 24, "outline only");
		// The western edge, at 10° E.
		int x = (int) Math.round(384 * 10 / 180.0);
		assertEquals(0xFF, filled.getRGB(x, 330) >>> 24);
	}

	@Test
	void showsTinyRegions() throws IOException {
		Region tiny = Region.of("tiny", "event", false, null, List.of(new GeoPos(50, 8), new GeoPos(50, 8.0001), new GeoPos(50.0001, 8.0001)));
		TileKey key = new TileKey(6, 33, 21);
		assertTrue(tiny.near(key, RegionTileMaker.MARGIN));
		BufferedImage image = draw(key, true, tiny);
		int red = 0;
		for (int x = 0; x < image.getWidth(); x++) {
			for (int y = 0; y < image.getHeight(); y++) {
				red += (image.getRGB(x, y) & 0xFFFFFF) == 0xEF4444 ? 1 : 0;
			}
		}
		assertTrue(red >= 9, red + " pixels");
	}

	@Test
	void knowsWhereRegionsAre() {
		assertTrue(BIG.contains(new GeoPos(30, 90)));
		assertFalse(BIG.contains(new GeoPos(61, 90)));
		assertFalse(BIG.near(new TileKey(1, 0, 1), RegionTileMaker.MARGIN));
		// A U: its middle is outside.
		Region u = Region.of("u", "plot", false, null, List.of(new GeoPos(0, 0), new GeoPos(0, 3), new GeoPos(3, 3), new GeoPos(3, 2.9),
				new GeoPos(0.1, 2.9), new GeoPos(0.1, 0.1), new GeoPos(3, 0.1), new GeoPos(3, 0)));
		assertEquals(new GeoPos(0, 0), u.spot());
	}
}
