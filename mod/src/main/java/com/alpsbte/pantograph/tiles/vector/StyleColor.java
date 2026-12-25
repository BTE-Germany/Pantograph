package com.alpsbte.pantograph.tiles.vector;

import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A colour of a style, its channels and opacity 0..1. */
record StyleColor(double red, double green, double blue, double alpha) {

	private static final Pattern FUNCTION = Pattern.compile("(rgb|hsl)a?\\(([^)]*)\\)");
	/** The names of colours that styles commonly use. */
	private static final Map<String, Integer> NAMES = Map.ofEntries(Map.entry("black", 0x000000), Map.entry("white", 0xFFFFFF),
			Map.entry("red", 0xFF0000), Map.entry("green", 0x008000), Map.entry("blue", 0x0000FF), Map.entry("yellow", 0xFFFF00),
			Map.entry("orange", 0xFFA500), Map.entry("gray", 0x808080), Map.entry("grey", 0x808080), Map.entry("lightgray", 0xD3D3D3),
			Map.entry("lightgrey", 0xD3D3D3), Map.entry("darkgray", 0xA9A9A9), Map.entry("darkgrey", 0xA9A9A9), Map.entry("silver", 0xC0C0C0),
			Map.entry("brown", 0xA52A2A), Map.entry("purple", 0x800080), Map.entry("pink", 0xFFC0CB), Map.entry("cyan", 0x00FFFF),
			Map.entry("magenta", 0xFF00FF), Map.entry("navy", 0x000080), Map.entry("beige", 0xF5F5DC));

	/** A CSS colour, or null if it is none. */
	static StyleColor parse(String text) {
		String css = text.strip().toLowerCase(Locale.ROOT);
		if (css.equals("transparent")) {
			return new StyleColor(0, 0, 0, 0);
		}
		if (NAMES.containsKey(css)) {
			return ofRgb(NAMES.get(css), 1);
		}
		try {
			if (css.startsWith("#")) {
				return hex(css.substring(1));
			}
			Matcher function = FUNCTION.matcher(css);
			if (!function.matches()) {
				return null;
			}
			String[] parts = function.group(2).strip().split("[\\s,/]+");
			if (parts.length < 3) {
				return null;
			}
			double alpha = parts.length > 3 ? number(parts[3], 1) : 1;
			if (function.group(1).equals("rgb")) {
				return new StyleColor(number(parts[0], 255), number(parts[1], 255), number(parts[2], 255), alpha);
			}
			return hsl(Double.parseDouble(parts[0].replace("deg", "")), number(parts[1], 1), number(parts[2], 1), alpha);
		} catch (NumberFormatException e) {
			return null;
		}
	}

	private static StyleColor hex(String digits) {
		String full = digits.length() <= 4 ? digits.replaceAll("(.)", "$1$1") : digits;
		if (full.length() != 6 && full.length() != 8) {
			return null;
		}
		return ofRgb(Integer.parseInt(full.substring(0, 6), 16), full.length() == 8 ? Integer.parseInt(full.substring(6), 16) / 255.0 : 1);
	}

	private static StyleColor ofRgb(int rgb, double alpha) {
		return new StyleColor((rgb >> 16 & 0xFF) / 255.0, (rgb >> 8 & 0xFF) / 255.0, (rgb & 0xFF) / 255.0, alpha);
	}

	/** A percentage, or a number up to {@code full}, as 0..1. */
	private static double number(String text, double full) {
		double value = text.endsWith("%") ? Double.parseDouble(text.substring(0, text.length() - 1)) / 100 : Double.parseDouble(text) / full;
		return Math.clamp(value, 0, 1);
	}

	private static StyleColor hsl(double hue, double saturation, double lightness, double alpha) {
		return new StyleColor(hslChannel(0, hue, saturation, lightness), hslChannel(8, hue, saturation, lightness),
				hslChannel(4, hue, saturation, lightness), alpha);
	}

	private static double hslChannel(int n, double hue, double saturation, double lightness) {
		double k = ((n + hue / 30) % 12 + 12) % 12;
		return lightness - saturation * Math.min(lightness, 1 - lightness) * Math.max(-1, Math.min(Math.min(k - 3, 9 - k), 1));
	}

	/** Between this colour and another, blended as light passing through both. */
	StyleColor mix(StyleColor other, double t) {
		double alpha = mix(this.alpha, other.alpha, t);
		if (alpha == 0) {
			return new StyleColor(0, 0, 0, 0);
		}
		return new StyleColor(mix(this.red * this.alpha, other.red * other.alpha, t) / alpha,
				mix(this.green * this.alpha, other.green * other.alpha, t) / alpha,
				mix(this.blue * this.alpha, other.blue * other.alpha, t) / alpha, alpha);
	}

	static double mix(double from, double to, double t) {
		return from + (to - from) * t;
	}

	int argb(double opacity) {
		return channel(this.alpha * opacity) << 24 | channel(this.red) << 16 | channel(this.green) << 8 | channel(this.blue);
	}

	private static int channel(double value) {
		return (int) Math.round(Math.clamp(value, 0, 1) * 255);
	}
}
