package com.alpsbte.pantograph.tiles.vector;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A decoded Mapbox vector tile (version 2). Layers and geometries are decoded when first asked for: a style draws only
 * some of them. Thread-safe.
 */
final class VectorTile {

	enum GeometryType {
		UNKNOWN(""), POINT("Point"), LINE("LineString"), POLYGON("Polygon");

		/** As styles write it. */
		final String styleName;

		GeometryType(String styleName) {
			this.styleName = styleName;
		}
	}

	/** Where the tile server has no tile: open sea, mostly. */
	static final VectorTile EMPTY = new VectorTile(new byte[0]);

	private final Map<String, ProtobufReader> unread = new HashMap<>();
	private final Map<String, Layer> layers = new HashMap<>();

	VectorTile(byte[] data) {
		ProtobufReader reader = new ProtobufReader(data);
		while (reader.hasMore()) {
			if (reader.nextField() != 3) {
				reader.skip();
				continue;
			}
			byte[] layer = reader.bytes();
			this.unread.put(nameOf(new ProtobufReader(layer)), new ProtobufReader(layer));
		}
	}

	private static String nameOf(ProtobufReader layer) {
		while (layer.hasMore()) {
			if (layer.nextField() == 1) {
				return layer.string();
			}
			layer.skip();
		}
		return "";
	}

	/** A layer's features; none if the tile doesn't have the layer. */
	synchronized List<Feature> features(String name) {
		ProtobufReader reader = this.unread.remove(name);
		if (reader != null) {
			this.layers.put(name, new Layer(reader));
		}
		Layer layer = this.layers.get(name);
		return layer == null ? List.of() : layer.features;
	}

	private static final class Layer {
		final List<String> keys = new ArrayList<>();
		final List<Object> values = new ArrayList<>();
		final List<Feature> features = new ArrayList<>();
		int extent = 4096;

		Layer(ProtobufReader reader) {
			while (reader.hasMore()) {
				switch (reader.nextField()) {
					case 2 -> this.features.add(new Feature(this, this.features.size(), reader.message()));
					case 3 -> this.keys.add(reader.string());
					case 4 -> this.values.add(value(reader.message()));
					case 5 -> this.extent = (int) reader.varint();
					default -> reader.skip();
				}
			}
			if (this.extent <= 0) {
				throw new IllegalArgumentException("Layer without an extent");
			}
		}

		/** Numbers as doubles, as styles know no other kind. */
		private static Object value(ProtobufReader reader) {
			Object value = null;
			while (reader.hasMore()) {
				switch (reader.nextField()) {
					case 1 -> value = reader.string();
					case 2 -> value = (double) reader.fixed32AsFloat();
					case 3 -> value = reader.fixed64AsDouble();
					case 4, 5 -> value = (double) reader.varint();
					case 6 -> value = (double) ProtobufReader.zigZag(reader.varint());
					case 7 -> value = reader.varint() != 0;
					default -> reader.skip();
				}
			}
			return value;
		}
	}

	static final class Feature {
		private final Layer layer;
		/** Its place in the layer. */
		final int index;
		private Double id;
		private int[] tags = new int[0];
		private GeometryType type = GeometryType.UNKNOWN;
		private int[] commands = new int[0];
		private Geometry geometry;

		private Feature(Layer layer, int index, ProtobufReader reader) {
			this.layer = layer;
			this.index = index;
			while (reader.hasMore()) {
				switch (reader.nextField()) {
					case 1 -> this.id = (double) reader.varint();
					case 2 -> this.tags = reader.packedInts();
					case 3 -> {
						int type = (int) reader.varint();
						this.type = type > 0 && type < GeometryType.values().length ? GeometryType.values()[type] : GeometryType.UNKNOWN;
					}
					case 4 -> this.commands = reader.packedInts();
					default -> reader.skip();
				}
			}
		}

		GeometryType type() {
			return this.type;
		}

		Double id() {
			return this.id;
		}

		/** A property: a string, double or boolean; null if the feature doesn't have it. */
		Object get(String key) {
			for (int i = 0; i + 1 < this.tags.length; i += 2) {
				if (this.tags[i] < this.layer.keys.size() && this.layer.keys.get(this.tags[i]).equals(key)) {
					return this.tags[i + 1] < this.layer.values.size() ? this.layer.values.get(this.tags[i + 1]) : null;
				}
			}
			return null;
		}

		synchronized Geometry geometry() {
			if (this.geometry == null) {
				this.geometry = Geometry.decode(this.commands, this.layer.extent);
				this.commands = null;
			}
			return this.geometry;
		}
	}

	/**
	 * A feature's points, lines or rings.
	 *
	 * @param parts  x and y alternating, each 0..1 across the tile and beyond it in the margin tiles overlap with
	 * @param bounds minX, minY, maxX, maxY
	 */
	record Geometry(List<float[]> parts, float[] bounds) {

		private static final int MOVE_TO = 1;
		private static final int LINE_TO = 2;
		private static final int CLOSE_PATH = 7;

		private static Geometry decode(int[] commands, int extent) {
			List<float[]> parts = new ArrayList<>();
			float[] bounds = {Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE};
			float[] part = new float[16];
			int length = 0;
			int x = 0;
			int y = 0;
			int at = 0;
			while (at < commands.length) {
				int command = commands[at] & 7;
				int count = commands[at] >>> 3;
				at++;
				if (command == CLOSE_PATH) {
					if (length >= 2) {
						part = ensure(part, length + 2);
						part[length] = part[0];
						part[length + 1] = part[1];
						length += 2;
					}
					continue;
				}
				if (command != MOVE_TO && command != LINE_TO) {
					throw new IllegalArgumentException("Unknown geometry command " + command);
				}
				for (int i = 0; i < count && at + 1 < commands.length; i++) {
					x += (int) ProtobufReader.zigZag(commands[at++] & 0xFFFFFFFFL);
					y += (int) ProtobufReader.zigZag(commands[at++] & 0xFFFFFFFFL);
					if (command == MOVE_TO && length > 0) {
						parts.add(Arrays.copyOf(part, length));
						length = 0;
					}
					part = ensure(part, length + 2);
					float px = (float) x / extent;
					float py = (float) y / extent;
					part[length++] = px;
					part[length++] = py;
					bounds[0] = Math.min(bounds[0], px);
					bounds[1] = Math.min(bounds[1], py);
					bounds[2] = Math.max(bounds[2], px);
					bounds[3] = Math.max(bounds[3], py);
				}
			}
			if (length > 0) {
				parts.add(Arrays.copyOf(part, length));
			}
			return new Geometry(List.copyOf(parts), bounds);
		}

		private static float[] ensure(float[] array, int length) {
			return length <= array.length ? array : Arrays.copyOf(array, Math.max(length, array.length * 2));
		}
	}
}
