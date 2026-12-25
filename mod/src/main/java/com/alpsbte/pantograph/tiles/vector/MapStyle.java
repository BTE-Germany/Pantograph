package com.alpsbte.pantograph.tiles.vector;

import com.alpsbte.pantograph.Pantograph;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A MapLibre style, as far as it is drawn here: its background, fill, line and symbol layers of one vector source.
 *
 * @param tilesUrl where the source's description (TileJSON) is, or null if the style has it itself
 * @param tiles    the source's tile URL if the style has it itself, else null
 * @param glyphs   URL of the fonts, with {fontstack} and {range}; or null
 * @param sprites  URLs of the icon sheets (without file extension) by the prefix of their icons' names
 */
record MapStyle(List<Layer> layers, String tilesUrl, String tiles, int maxZoom, String glyphs, Map<String, String> sprites) {

	enum LayerType { BACKGROUND, FILL, LINE, SYMBOL }

	/** @param properties its paint and layout properties */
	record Layer(String id, LayerType type, String sourceLayer, double minZoom, double maxZoom, Expression filter,
			Map<String, Expression> properties) {

		boolean visibleAt(double zoom) {
			return zoom >= this.minZoom && zoom < this.maxZoom;
		}

		private Expression property(String name) {
			return this.properties.getOrDefault(name, Expression.constant(null));
		}

		double number(String name, Expression.Scope scope, double fallback) {
			return this.property(name).number(scope, fallback);
		}

		boolean flag(String name, Expression.Scope scope) {
			return this.property(name).truth(scope);
		}

		String text(String name, Expression.Scope scope, String fallback) {
			String text = this.property(name).text(scope);
			return text.isEmpty() ? fallback : text;
		}

		/** The colour with its opacity as ARGB; 0 if nothing is to be drawn. */
		int color(String name, String opacityName, Expression.Scope scope, int fallback) {
			StyleColor color = this.property(name).color(scope);
			double opacity = Math.clamp(this.number(opacityName, scope, 1), 0, 1);
			int argb = color == null ? new StyleColor((fallback >> 16 & 0xFF) / 255.0, (fallback >> 8 & 0xFF) / 255.0, (fallback & 0xFF) / 255.0,
					(fallback >>> 24) / 255.0).argb(opacity) : color.argb(opacity);
			return argb >>> 24 == 0 ? 0 : argb;
		}

		/** A list of numbers; {@code fallback} if it isn't one of the same length (of any length if that is null). */
		double[] numbers(String name, Expression.Scope scope, double[] fallback) {
			if (!(this.property(name).evaluate(scope) instanceof List<?> list) || !list.stream().allMatch(Double.class::isInstance)
					|| fallback != null && list.size() != fallback.length) {
				return fallback;
			}
			return list.stream().mapToDouble(value -> (Double) value).toArray();
		}

		/** The fonts to use, the preferred first. */
		List<String> fonts(Expression.Scope scope) {
			return this.property("text-font").evaluate(scope) instanceof List<?> list && !list.isEmpty()
					? list.stream().map(Expression::asText).toList() : List.of("Open Sans Regular");
		}
	}

	/** @throws RuntimeException if it isn't a style with a vector source */
	static MapStyle parse(String json) {
		JsonObject style = JsonParser.parseString(json).getAsJsonObject();
		JsonObject sources = style.getAsJsonObject("sources");
		String vectorSource = null;
		List<Layer> layers = new ArrayList<>();
		for (JsonElement element : style.getAsJsonArray("layers")) {
			JsonObject layer = element.getAsJsonObject();
			String id = string(layer, "id", "?");
			LayerType type = switch (string(layer, "type", "")) {
				case "background" -> LayerType.BACKGROUND;
				case "fill", "fill-extrusion" -> LayerType.FILL;
				case "line" -> LayerType.LINE;
				case "symbol" -> LayerType.SYMBOL;
				default -> null;
			};
			String source = string(layer, "source", null);
			if (type != LayerType.BACKGROUND && source != null && vectorSource == null
					&& string(sources.getAsJsonObject(source), "type", "").equals("vector")) {
				vectorSource = source;
			}
			if (type == null || type != LayerType.BACKGROUND && (source == null || !source.equals(vectorSource))) {
				Pantograph.LOGGER.debug("Style layer {} is not drawn: only one vector source is", id);
				continue;
			}
			try {
				Map<String, Expression> properties = new HashMap<>();
				boolean hidden = false;
				for (String group : List.of("layout", "paint")) {
					if (!layer.has(group)) {
						continue;
					}
					for (Map.Entry<String, JsonElement> property : layer.getAsJsonObject(group).entrySet()) {
						String name = property.getKey().replace("fill-extrusion-", "fill-");
						hidden |= name.equals("visibility") && Expression.asText(Expression.literal(property.getValue())).equals("none");
						boolean text = name.equals("text-field") || name.equals("icon-image");
						properties.put(name, text ? Expression.compileText(property.getValue()) : Expression.compile(property.getValue()));
					}
				}
				if (!hidden) {
					layers.add(new Layer(id, type, string(layer, "source-layer", ""), number(layer, "minzoom", 0), number(layer, "maxzoom", 99),
							Expression.compileFilter(layer.get("filter")), Map.copyOf(properties)));
				}
			} catch (Expression.Unsupported | IllegalStateException | UnsupportedOperationException | IndexOutOfBoundsException e) {
				Pantograph.LOGGER.warn("Style layer {} is left out, it uses {}", id, e.getMessage());
			}
		}
		if (vectorSource == null) {
			throw new IllegalArgumentException("The style has no vector source");
		}
		JsonObject source = sources.getAsJsonObject(vectorSource);
		return new MapStyle(List.copyOf(layers), string(source, "url", null),
				source.has("tiles") ? source.getAsJsonArray("tiles").get(0).getAsString() : null, (int) number(source, "maxzoom", 22),
				string(style, "glyphs", null), sprites(style.get("sprite")));
	}

	private static Map<String, String> sprites(JsonElement json) {
		Map<String, String> sprites = new LinkedHashMap<>();
		if (json != null && json.isJsonArray()) {
			for (JsonElement sprite : json.getAsJsonArray()) {
				String id = string(sprite.getAsJsonObject(), "id", "default");
				sprites.put(id.equals("default") ? "" : id + ":", string(sprite.getAsJsonObject(), "url", ""));
			}
		} else if (json != null && json.isJsonPrimitive() && !json.getAsString().isBlank()) {
			sprites.put("", json.getAsString());
		}
		return sprites;
	}

	static String string(JsonObject json, String name, String fallback) {
		return json != null && json.has(name) && json.get(name).isJsonPrimitive() ? json.get(name).getAsString() : fallback;
	}

	static double number(JsonObject json, String name, double fallback) {
		return json.has(name) && json.get(name).isJsonPrimitive() ? json.get(name).getAsDouble() : fallback;
	}
}
