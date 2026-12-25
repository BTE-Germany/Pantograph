package com.alpsbte.pantograph.tiles.vector;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Writes vector tiles for tests. */
final class TestTile {

	private final ByteArrayOutputStream tile = new ByteArrayOutputStream();
	private ByteArrayOutputStream layer;
	private final List<String> keys = new ArrayList<>();
	private final List<Object> values = new ArrayList<>();

	TestTile layer(String name) {
		this.finishLayer();
		this.layer = new ByteArrayOutputStream();
		bytes(this.layer, 1, name.getBytes(StandardCharsets.UTF_8));
		return this;
	}

	/** @param type 1 point, 2 line, 3 area; {@code points}: x and y alternating, of 4096 */
	TestTile feature(int type, Map<String, Object> properties, int[] points) {
		ByteArrayOutputStream feature = new ByteArrayOutputStream();
		ByteArrayOutputStream tags = new ByteArrayOutputStream();
		properties.forEach((key, value) -> {
			varint(tags, this.keys.size());
			varint(tags, this.values.size());
			this.keys.add(key);
			this.values.add(value);
		});
		bytes(feature, 2, tags.toByteArray());
		varint(feature, 3 << 3);
		varint(feature, type);
		ByteArrayOutputStream geometry = new ByteArrayOutputStream();
		for (int i = 0; i < points.length; i += 2) {
			if (i == 0) {
				varint(geometry, 1 << 3 | 1);
			} else if (i == 2) {
				varint(geometry, (points.length / 2 - 1) << 3 | 2);
			}
			for (int axis = 0; axis < 2; axis++) {
				int delta = points[i + axis] - (i == 0 ? 0 : points[i + axis - 2]);
				varint(geometry, (delta << 1) ^ (delta >> 31));
			}
		}
		if (type == 3) {
			varint(geometry, 1 << 3 | 7);
		}
		bytes(feature, 4, geometry.toByteArray());
		bytes(this.layer, 2, feature.toByteArray());
		return this;
	}

	byte[] bytes() {
		this.finishLayer();
		return this.tile.toByteArray();
	}

	VectorTile build() {
		return new VectorTile(this.bytes());
	}

	private void finishLayer() {
		if (this.layer == null) {
			return;
		}
		this.keys.forEach(key -> bytes(this.layer, 3, key.getBytes(StandardCharsets.UTF_8)));
		for (Object value : this.values) {
			ByteArrayOutputStream message = new ByteArrayOutputStream();
			switch (value) {
				case String text -> bytes(message, 1, text.getBytes(StandardCharsets.UTF_8));
				case Integer number -> {
					varint(message, 4 << 3);
					varint(message, number);
				}
				case Boolean truth -> {
					varint(message, 7 << 3);
					varint(message, truth ? 1 : 0);
				}
				default -> throw new IllegalArgumentException();
			}
			bytes(this.layer, 4, message.toByteArray());
		}
		bytes(this.tile, 3, this.layer.toByteArray());
		this.layer = null;
		this.keys.clear();
		this.values.clear();
	}

	static void bytes(ByteArrayOutputStream out, int field, byte[] data) {
		varint(out, field << 3 | 2);
		varint(out, data.length);
		out.writeBytes(data);
	}

	static void varint(ByteArrayOutputStream out, long value) {
		while ((value & ~0x7FL) != 0) {
			out.write((int) (value & 0x7F | 0x80));
			value >>>= 7;
		}
		out.write((int) value);
	}
}
