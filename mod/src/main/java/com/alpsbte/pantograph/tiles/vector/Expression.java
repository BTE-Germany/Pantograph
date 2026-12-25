package com.alpsbte.pantograph.tiles.vector;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A value in a MapLibre style that may depend on the zoom and the feature: an expression, one of the older functions
 * with stops, or a constant. Values are strings, doubles, booleans, {@link StyleColor}s, lists of these, or null.
 *
 * @see <a href="https://maplibre.org/maplibre-style-spec/expressions/">The style specification</a>
 */
@FunctionalInterface
interface Expression {

	/** What a value depends on; {@code feature} is null for a background. */
	record Scope(double zoom, VectorTile.Feature feature) {}

	Object evaluate(Scope scope);

	default double number(Scope scope, double fallback) {
		return this.evaluate(scope) instanceof Double number && !number.isNaN() ? number : fallback;
	}

	/** Null if it isn't one. */
	default StyleColor color(Scope scope) {
		return asColor(this.evaluate(scope));
	}

	default String text(Scope scope) {
		return asText(this.evaluate(scope));
	}

	default boolean truth(Scope scope) {
		return asBoolean(this.evaluate(scope));
	}

	/** Something in a style this can't draw. The layer it is in is left out. */
	final class Unsupported extends RuntimeException {
		Unsupported(String what) {
			super(what);
		}
	}

	Pattern TOKEN = Pattern.compile("\\{([^{}]+)}");

	/** The value of a layer's property. */
	static Expression compile(JsonElement json) {
		if (json instanceof JsonObject object) {
			return function(object);
		}
		if (json instanceof JsonArray array) {
			boolean operator = !array.isEmpty() && isString(array.get(0)) && Operators.known(array.get(0).getAsString());
			return operator ? Operators.compile(array, Map.of()) : constant(literal(array));
		}
		return constant(literal(json));
	}

	/** Like {@link #compile}, with {@code {name}} in constant texts replaced by the feature's properties. */
	static Expression compileText(JsonElement json) {
		Expression value = compile(json);
		if (json instanceof JsonArray) {
			return value;
		}
		return scope -> value.evaluate(scope) instanceof String template ? replaceTokens(template, scope) : "";
	}

	private static String replaceTokens(String template, Scope scope) {
		Matcher tokens = TOKEN.matcher(template);
		return tokens.replaceAll(token -> Matcher.quoteReplacement(asText(scope.feature().get(token.group(1)))));
	}

	static Expression constant(Object value) {
		return scope -> value;
	}

	static boolean isString(JsonElement json) {
		return json.isJsonPrimitive() && json.getAsJsonPrimitive().isString();
	}

	static Object literal(JsonElement json) {
		if (json.isJsonNull()) {
			return null;
		}
		if (json instanceof JsonArray array) {
			List<Object> values = new ArrayList<>();
			array.forEach(each -> values.add(literal(each)));
			return values;
		}
		if (json.isJsonObject()) {
			throw new Unsupported("an object as a value");
		}
		if (json.getAsJsonPrimitive().isBoolean()) {
			return json.getAsBoolean();
		}
		return isString(json) ? json.getAsString() : (Object) json.getAsDouble();
	}

	static StyleColor asColor(Object value) {
		return value instanceof StyleColor color ? color : value instanceof String text ? StyleColor.parse(text) : null;
	}

	static boolean asBoolean(Object value) {
		return switch (value) {
			case null -> false;
			case Boolean truth -> truth;
			case Double number -> number != 0 && !number.isNaN();
			case String text -> !text.isEmpty();
			default -> true;
		};
	}

	/** Whole numbers without a decimal point. */
	static String asText(Object value) {
		return switch (value) {
			case null -> "";
			case Double number when number == Math.rint(number) && Math.abs(number) < 1e15 -> Long.toString(number.longValue());
			default -> value.toString();
		};
	}

	/** Between two values: numbers, colours or lists of numbers. */
	static Object mix(Object from, Object to, double t) {
		if (from instanceof Double a && to instanceof Double b) {
			return StyleColor.mix(a, b, t);
		}
		if (from instanceof List<?> a && to instanceof List<?> b && a.size() == b.size()) {
			List<Object> mixed = new ArrayList<>();
			for (int i = 0; i < a.size(); i++) {
				mixed.add(mix(a.get(i), b.get(i), t));
			}
			return mixed;
		}
		StyleColor a = asColor(from);
		StyleColor b = asColor(to);
		return a != null && b != null ? a.mix(b, t) : from;
	}

	/** How far an input is between two stops, 0..1. */
	static double progress(double input, double base, double lower, double upper) {
		double range = upper - lower;
		double along = input - lower;
		if (range == 0) {
			return 0;
		}
		return base == 1 ? along / range : (Math.pow(base, along) - 1) / (Math.pow(base, range) - 1);
	}

	/** The value at an input between stops. {@code base} NaN: the last stop's before it, without steps in between. */
	static Object atStops(double input, double base, double[] inputs, List<Expression> outputs, Scope scope) {
		int next = 0;
		while (next < inputs.length && inputs[next] <= input) {
			next++;
		}
		if (next == 0 || next == inputs.length || Double.isNaN(base)) {
			return outputs.get(Math.max(0, next - 1)).evaluate(scope);
		}
		return mix(outputs.get(next - 1).evaluate(scope), outputs.get(next).evaluate(scope),
				progress(input, base, inputs[next - 1], inputs[next]));
	}

	/** The older {@code {"stops": …}} form. */
	private static Expression function(JsonObject json) {
		if (!json.has("stops")) {
			throw new Unsupported("a function without stops");
		}
		JsonArray stops = json.getAsJsonArray("stops");
		String property = json.has("property") ? json.get("property").getAsString() : null;
		Object fallback = json.has("default") ? literal(json.get("default")) : null;
		List<Expression> outputs = new ArrayList<>();
		for (JsonElement stop : stops) {
			outputs.add(constant(literal(stop.getAsJsonArray().get(1))));
		}
		String type = json.has("type") ? json.get("type").getAsString() : "";
		JsonElement first = stops.isEmpty() ? null : stops.get(0).getAsJsonArray().get(0);
		if (type.equals("categorical") || first != null && isString(first)) {
			List<Object> inputs = new ArrayList<>();
			stops.forEach(stop -> inputs.add(literal(stop.getAsJsonArray().get(0))));
			return scope -> {
				int index = inputs.indexOf(property == null ? (Object) scope.zoom() : scope.feature().get(property));
				return index < 0 ? fallback : outputs.get(index).evaluate(scope);
			};
		}
		if (first == null || first.isJsonObject()) {
			throw new Unsupported("a function of zoom and property");
		}
		double[] inputs = new double[stops.size()];
		boolean continuous = !type.equals("interval");
		for (int i = 0; i < inputs.length; i++) {
			inputs[i] = stops.get(i).getAsJsonArray().get(0).getAsDouble();
			JsonElement output = stops.get(i).getAsJsonArray().get(1);
			// Names ("point", "line") and yes or no have nothing in between.
			continuous &= !output.isJsonPrimitive() || output.getAsJsonPrimitive().isNumber()
					|| isString(output) && StyleColor.parse(output.getAsString()) != null;
		}
		double base = !continuous ? Double.NaN : json.has("base") ? json.get("base").getAsDouble() : 1;
		return scope -> {
			Object input = property == null ? (Object) scope.zoom() : scope.feature().get(property);
			return input instanceof Double number ? atStops(number, base, inputs, outputs, scope) : fallback;
		};
	}

	/** A layer's filter, in the older form ({@code ["==", "class", "wood"]}), as an expression, or a mix of both. */
	static Expression compileFilter(JsonElement json) {
		if (!(json instanceof JsonArray array) || array.isEmpty()) {
			return constant(json == null || !json.isJsonPrimitive() || json.getAsBoolean());
		}
		String operator = array.get(0).getAsString();
		if (List.of("all", "any", "none").contains(operator)) {
			List<Expression> parts = new ArrayList<>();
			for (int i = 1; i < array.size(); i++) {
				parts.add(compileFilter(array.get(i)));
			}
			return switch (operator) {
				case "all" -> scope -> parts.stream().allMatch(part -> part.truth(scope));
				case "any" -> scope -> parts.stream().anyMatch(part -> part.truth(scope));
				default -> scope -> parts.stream().noneMatch(part -> part.truth(scope));
			};
		}
		boolean older = array.size() > 1 && isString(array.get(1)) && (operator.startsWith("!") && operator.length() > 2
				|| operator.equals("has") || (array.size() < 3 || !array.get(2).isJsonArray()));
		if (!older || operator.equals("get") || operator.equals("literal")) {
			return Operators.compile(array, Map.of());
		}
		String key = array.get(1).getAsString();
		List<Object> values = new ArrayList<>();
		for (int i = 2; i < array.size(); i++) {
			values.add(literal(array.get(i)));
		}
		Expression property = key.equals("$type") ? scope -> scope.feature().type().styleName
				: key.equals("$id") ? scope -> scope.feature().id() : scope -> scope.feature().get(key);
		return switch (operator) {
			case "has" -> scope -> property.evaluate(scope) != null;
			case "!has" -> scope -> property.evaluate(scope) == null;
			case "in" -> scope -> values.contains(property.evaluate(scope));
			case "!in" -> scope -> !values.contains(property.evaluate(scope));
			case "==" -> scope -> Objects.equals(property.evaluate(scope), values.getFirst());
			case "!=" -> scope -> !Objects.equals(property.evaluate(scope), values.getFirst());
			case "<", "<=", ">", ">=" -> scope -> Operators.compare(operator, property.evaluate(scope), values.getFirst());
			default -> throw new Unsupported("the filter " + operator);
		};
	}
}
