package com.alpsbte.pantograph.bteg;

import com.alpsbte.pantograph.tiles.TileKey;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Regions that can be found by where they are, without looking at each: there are tens of thousands around the world. They
 * are halved by their places until few are left together, and each half knows the box around its regions. Immutable.
 */
final class RegionIndex {

	static final RegionIndex EMPTY = new RegionIndex(List.of());
	private static final int LEAF = 8;

	/** Either two halves or some regions. {@code bounds} as in {@link Region#bounds}. */
	private record Node(double[] bounds, Node first, Node second, List<Region> regions) {}

	private final Map<String, Region> byId;
	/** May have regions that aren't in {@link #byId} anymore. */
	private final Node root;

	RegionIndex(Collection<Region> regions) {
		this.byId = new HashMap<>();
		regions.forEach(region -> this.byId.put(region.id(), region));
		this.root = this.byId.isEmpty() ? null : node(new ArrayList<>(this.byId.values()));
	}

	private RegionIndex(Map<String, Region> byId, Node root) {
		this.byId = byId;
		this.root = root;
	}

	private static Node node(List<Region> regions) {
		double[] bounds = {Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE};
		for (Region region : regions) {
			bounds[0] = Math.min(bounds[0], region.bounds()[0]);
			bounds[1] = Math.min(bounds[1], region.bounds()[1]);
			bounds[2] = Math.max(bounds[2], region.bounds()[2]);
			bounds[3] = Math.max(bounds[3], region.bounds()[3]);
		}
		if (regions.size() <= LEAF) {
			return new Node(bounds, null, null, List.copyOf(regions));
		}
		int axis = bounds[2] - bounds[0] >= bounds[3] - bounds[1] ? 0 : 1;
		regions.sort(Comparator.comparingDouble(region -> region.bounds()[axis] + region.bounds()[axis + 2]));
		int half = regions.size() / 2;
		return new Node(bounds, node(regions.subList(0, half)), node(regions.subList(half, regions.size())), null);
	}

	int size() {
		return this.byId.size();
	}

	Collection<Region> all() {
		return this.byId.values();
	}

	/** Null if there is none. */
	Region byId(String id) {
		return this.byId.get(id);
	}

	/** With one of them as it is now, or without it if {@code now} is null. */
	RegionIndex with(String id, Region now) {
		Map<String, Region> regions = new HashMap<>(this.byId);
		regions.remove(id);
		if (now != null) {
			regions.put(now.id(), now);
		}
		return new RegionIndex(regions.values());
	}

	/** Without some of them; quick. */
	RegionIndex without(Collection<Region> some) {
		if (some.isEmpty()) {
			return this;
		}
		Map<String, Region> regions = new HashMap<>(this.byId);
		some.forEach(region -> regions.remove(region.id()));
		return new RegionIndex(regions, this.root);
	}

	/** Those whose bounds touch a box, in Web Mercator (0..1 across the world). */
	List<Region> in(double minX, double minY, double maxX, double maxY) {
		List<Region> found = new ArrayList<>();
		this.any(this.root, new double[] {minX, minY, maxX, maxY}, region -> {
			found.add(region);
			return false;
		});
		return found;
	}

	/** Those that come within {@code margin} (of a tile's side) of a tile, going by their bounds. */
	List<Region> near(TileKey tile, double margin) {
		double[] box = box(tile, margin);
		return this.in(box[0], box[1], box[2], box[3]);
	}

	/** Whether there is one of those. */
	boolean anyNear(TileKey tile, double margin) {
		return this.any(this.root, box(tile, margin), region -> true);
	}

	private static double[] box(TileKey tile, double margin) {
		double perSide = TileKey.tilesPerSide(tile.z());
		return new double[] {(tile.x() - margin) / perSide, (tile.y() - margin) / perSide, (tile.x() + 1 + margin) / perSide,
				(tile.y() + 1 + margin) / perSide};
	}

	/** Goes through the regions in the box until one fits. */
	private boolean any(Node node, double[] box, Predicate<Region> fits) {
		if (node == null || !touch(node.bounds(), box)) {
			return false;
		}
		if (node.regions() == null) {
			return this.any(node.first(), box, fits) || this.any(node.second(), box, fits);
		}
		for (Region region : node.regions()) {
			if (touch(region.bounds(), box) && this.byId.containsKey(region.id()) && fits.test(region)) {
				return true;
			}
		}
		return false;
	}

	private static boolean touch(double[] a, double[] b) {
		return a[2] >= b[0] && a[0] <= b[2] && a[3] >= b[1] && a[1] <= b[3];
	}
}
