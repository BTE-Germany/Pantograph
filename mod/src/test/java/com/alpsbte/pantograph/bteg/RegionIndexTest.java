package com.alpsbte.pantograph.bteg;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.alpsbte.pantograph.projection.GeoPos;
import com.alpsbte.pantograph.tiles.TileKey;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class RegionIndexTest {

	private static Region square(String id, double lat, double lon, double side) {
		return Region.ofWorld(id, true, null, List.of(new GeoPos(lat, lon), new GeoPos(lat, lon + side), new GeoPos(lat + side, lon + side),
				new GeoPos(lat + side, lon)));
	}

	private static Set<String> ids(List<Region> regions) {
		Set<String> ids = regions.stream().map(Region::id).collect(Collectors.toSet());
		assertEquals(ids.size(), regions.size(), "none twice");
		return ids;
	}

	@Test
	void findsTheSameAsLookingAtEach() {
		Random random = new Random(1);
		List<Region> regions = new ArrayList<>();
		for (int i = 0; i < 2000; i++) {
			// Many in a few places, as in real life, and some on the very same spot.
			double lat = random.nextInt(5) * 10 + (i % 7 == 0 ? 0 : random.nextGaussian());
			regions.add(square("r" + i, lat, random.nextInt(5) * 20 + (i % 7 == 0 ? 0 : random.nextGaussian()), Math.pow(10, -random.nextInt(5))));
		}
		RegionIndex index = new RegionIndex(regions);
		assertEquals(2000, index.size());
		int found = 0;
		for (int i = 0; i < 500; i++) {
			double x = 0.5 + random.nextDouble() * 0.3;
			double y = 0.3 + random.nextDouble() * 0.2;
			double side = Math.pow(10, -random.nextInt(6));
			Set<String> expected = new HashSet<>();
			for (Region region : regions) {
				double[] bounds = region.bounds();
				if (bounds[0] <= x + side && bounds[2] >= x && bounds[1] <= y + side && bounds[3] >= y) {
					expected.add(region.id());
				}
			}
			assertEquals(expected, ids(index.in(x, y, x + side, y + side)));
			found += expected.size();
		}
		assertTrue(found > 1000, "the test finds something: " + found);
	}

	@Test
	void findsThoseOnATile() {
		RegionIndex index = new RegionIndex(List.of(square("east", 30, 90, 1), square("west", -30, -90, 1)));
		assertEquals(Set.of("east"), ids(index.near(new TileKey(1, 1, 0), RegionTileMaker.MARGIN)));
		assertEquals(Set.of("west"), ids(index.near(new TileKey(1, 0, 1), RegionTileMaker.MARGIN)));
		assertEquals(Set.of("east", "west"), ids(index.near(new TileKey(0, 0, 0), RegionTileMaker.MARGIN)));
		assertTrue(index.anyNear(new TileKey(1, 1, 0), 0));
		assertFalse(index.anyNear(new TileKey(1, 1, 1), 0));
		// Next to the tile's edge at the equator and 0°.
		RegionIndex edge = new RegionIndex(List.of(square("edge", 1, 1, 1)));
		assertFalse(edge.anyNear(new TileKey(1, 0, 0), 0));
		assertTrue(edge.anyNear(new TileKey(1, 0, 0), RegionTileMaker.MARGIN));
		assertFalse(RegionIndex.EMPTY.anyNear(new TileKey(0, 0, 0), 0));
	}

	@Test
	void changesOne() {
		RegionIndex index = new RegionIndex(List.of(square("a", 0, 0, 1), square("b", 10, 10, 1)));
		RegionIndex moved = index.with("a", square("a", 20, 20, 1));
		assertEquals(2, moved.size());
		assertEquals(new GeoPos(20, 20), moved.byId("a").polygon().getFirst());
		assertNull(index.with("a", null).byId("a"));
		assertEquals(3, index.with("c", square("c", 5, 5, 1)).size());
		RegionIndex without = index.without(List.of(index.byId("b")));
		assertEquals(1, without.size());
		assertEquals(Set.of("a"), ids(without.in(0, 0, 1, 1)));
		assertEquals(2, index.size(), "itself stays as it is");
	}
}
