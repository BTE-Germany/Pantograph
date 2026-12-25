package com.alpsbte.pantograph.tiles.vector;

import com.alpsbte.pantograph.Pantograph;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** A style's fonts: glyphs as signed distance fields, from which text of any size, angle and outline is drawn. Thread-safe. */
final class Glyphs {

	/** The size the glyphs are drawn at, in the units of their measures. */
	static final double SIZE = 24;
	/** Extra pixels around each glyph's bitmap. */
	static final int BORDER = 3;
	/** What the field changes by from one pixel to the next, of 1. */
	static final double PER_PIXEL = 1.0 / 8;
	/** The field's value at the outline. */
	static final double EDGE = 0.75;

	private static final Duration TTL = Duration.ofDays(90);
	/** For fonts the server doesn't have. */
	private static final List<String> FALLBACKS = List.of("Noto Sans Regular", "Open Sans Regular");
	private static final Map<Integer, Glyph> NONE = Map.of();

	/** A glyph; {@code field} is (width + 2 × BORDER) × (height + 2 × BORDER), or null for one without ink. */
	record Glyph(byte[] field, int width, int height, int left, int top, int advance) {

		/** The field at a position in its pixels, between them blended; 0 outside. */
		double at(double x, double y) {
			int x0 = (int) Math.floor(x);
			int y0 = (int) Math.floor(y);
			double fx = x - x0;
			double fy = y - y0;
			return (this.pixel(x0, y0) * (1 - fx) + this.pixel(x0 + 1, y0) * fx) * (1 - fy)
					+ (this.pixel(x0, y0 + 1) * (1 - fx) + this.pixel(x0 + 1, y0 + 1) * fx) * fy;
		}

		private double pixel(int x, int y) {
			int columns = this.width + 2 * BORDER;
			return x < 0 || y < 0 || x >= columns || y >= this.height + 2 * BORDER ? 0 : (this.field[y * columns + x] & 0xFF) / 255.0;
		}
	}

	private final String url;
	private final RemoteFiles files;
	/** Per font and range of 256 characters. */
	private final Map<String, Map<Integer, Glyph>> ranges = new ConcurrentHashMap<>();

	Glyphs(String url, RemoteFiles files) {
		this.url = url;
		this.files = files;
	}

	/** The glyph from the first font that has it, or null if none does. */
	Glyph glyph(List<String> fonts, int character) throws IOException, InterruptedException {
		for (List<String> names : List.of(fonts, FALLBACKS)) {
			for (String font : names) {
				Glyph glyph = this.range(font, character >> 8).get(character);
				if (glyph != null) {
					return glyph;
				}
			}
		}
		return null;
	}

	private Map<Integer, Glyph> range(String font, int range) throws IOException, InterruptedException {
		if (this.url == null || range > 0xFF) {
			return NONE;
		}
		String key = font + "/" + range;
		Map<Integer, Glyph> glyphs = this.ranges.get(key);
		if (glyphs == null) {
			byte[] data = this.files.get(this.url.replace("{fontstack}", URLEncoder.encode(font, StandardCharsets.UTF_8).replace("+", "%20"))
					.replace("{range}", (range << 8) + "-" + ((range << 8) + 255)), TTL);
			try {
				glyphs = data == null ? NONE : decode(new ProtobufReader(data));
			} catch (IllegalArgumentException e) {
				Pantograph.LOGGER.warn("The glyphs of {} can't be read: {}", key, e.getMessage());
				glyphs = NONE;
			}
			this.ranges.put(key, glyphs);
		}
		return glyphs;
	}

	private static Map<Integer, Glyph> decode(ProtobufReader file) {
		Map<Integer, Glyph> glyphs = new HashMap<>();
		while (file.hasMore()) {
			if (file.nextField() != 1) {
				file.skip();
				continue;
			}
			ProtobufReader stack = file.message();
			while (stack.hasMore()) {
				if (stack.nextField() == 3) {
					decodeGlyph(stack.message(), glyphs);
				} else {
					stack.skip();
				}
			}
		}
		return glyphs;
	}

	private static void decodeGlyph(ProtobufReader reader, Map<Integer, Glyph> glyphs) {
		int character = 0;
		byte[] field = null;
		int[] measures = new int[8];
		while (reader.hasMore()) {
			int number = reader.nextField();
			switch (number) {
				case 1 -> character = (int) reader.varint();
				case 2 -> field = reader.bytes();
				case 3, 4, 7 -> measures[number] = (int) reader.varint();
				case 5, 6 -> measures[number] = (int) ProtobufReader.zigZag(reader.varint());
				default -> reader.skip();
			}
		}
		boolean inked = field != null && measures[3] > 0 && measures[4] > 0
				&& field.length == (measures[3] + 2 * BORDER) * (measures[4] + 2 * BORDER);
		glyphs.put(character, new Glyph(inked ? field : null, measures[3], measures[4], measures[5], measures[6], measures[7]));
	}
}
