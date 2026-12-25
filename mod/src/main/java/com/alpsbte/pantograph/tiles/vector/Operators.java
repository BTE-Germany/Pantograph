package com.alpsbte.pantograph.tiles.vector;

import com.alpsbte.pantograph.tiles.vector.Expression.Scope;
import com.alpsbte.pantograph.tiles.vector.Expression.Unsupported;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.DoubleBinaryOperator;
import java.util.function.DoubleUnaryOperator;

/** The operators of style {@link Expression}s. */
final class Operators {

	private static final Map<String, DoubleUnaryOperator> UNARY = Map.ofEntries(Map.entry("abs", Math::abs), Map.entry("ceil", Math::ceil),
			Map.entry("floor", Math::floor), Map.entry("round", Math::round), Map.entry("sqrt", Math::sqrt), Map.entry("ln", Math::log),
			Map.entry("log10", Math::log10), Map.entry("log2", value -> Math.log(value) / Math.log(2)), Map.entry("sin", Math::sin),
			Map.entry("cos", Math::cos), Map.entry("tan", Math::tan));
	private static final Map<String, DoubleBinaryOperator> ARITHMETIC = Map.of("+", Double::sum, "*", (a, b) -> a * b, "-", (a, b) -> a - b,
			"/", (a, b) -> a / b, "%", (a, b) -> a % b, "^", Math::pow, "min", Math::min, "max", Math::max);
	private static final Set<String> OTHERS = Set.of("literal", "get", "has", "!", "==", "!=", "<", "<=", ">", ">=", "all", "any", "case",
			"match", "coalesce", "step", "interpolate", "interpolate-hcl", "interpolate-lab", "zoom", "to-number", "to-string", "to-boolean",
			"to-color", "concat", "upcase", "downcase", "slice", "in", "index-of", "length", "at", "geometry-type", "id", "string", "number",
			"boolean", "array", "image", "format", "let", "var", "rgb", "rgba", "pi", "e", "ln2", "feature-state", "typeof");

	private Operators() {}

	static boolean known(String operator) {
		return OTHERS.contains(operator) || UNARY.containsKey(operator) || ARITHMETIC.containsKey(operator);
	}

	private static Expression argument(JsonElement json, Map<String, Expression> variables) {
		return json instanceof JsonArray array ? compile(array, variables) : Expression.constant(Expression.literal(json));
	}

	static Expression compile(JsonArray json, Map<String, Expression> variables) {
		if (json.isEmpty() || !Expression.isString(json.get(0))) {
			throw new Unsupported("an array without an operator");
		}
		String operator = json.get(0).getAsString();
		int count = json.size() - 1;
		switch (operator) {
			case "literal" -> {
				return Expression.constant(Expression.literal(json.get(1)));
			}
			case "let" -> {
				Map<String, Expression> inner = new HashMap<>(variables);
				for (int i = 1; i + 1 < json.size(); i += 2) {
					inner.put(json.get(i).getAsString(), argument(json.get(i + 1), variables));
				}
				return argument(json.get(count), inner);
			}
			case "var" -> {
				Expression value = variables.get(json.get(1).getAsString());
				if (value == null) {
					throw new Unsupported("an unknown variable");
				}
				return value;
			}
			case "interpolate", "interpolate-hcl", "interpolate-lab" -> {
				JsonArray kind = json.get(1).getAsJsonArray();
				double base = kind.get(0).getAsString().equals("exponential") ? kind.get(1).getAsDouble() : 1;
				return stops(json, 3, base, argument(json.get(2), variables), variables);
			}
			case "step" -> {
				return steps(json, argument(json.get(1), variables), variables);
			}
			case "match" -> {
				return match(json, variables);
			}
			case "format" -> {
				// Texts, each followed by how to write it, which is left out.
				List<Expression> texts = new ArrayList<>();
				for (int i = 1; i < json.size(); i++) {
					if (!json.get(i).isJsonObject()) {
						texts.add(argument(json.get(i), variables));
					}
				}
				return scope -> join(texts, scope);
			}
			default -> {}
		}
		List<Expression> arguments = new ArrayList<>();
		for (int i = 1; i < json.size(); i++) {
			if (!json.get(i).isJsonObject()) { // options, e.g. a collation
				arguments.add(argument(json.get(i), variables));
			}
		}
		return operation(operator, arguments);
	}

	private static Expression operation(String operator, List<Expression> arguments) {
		int count = arguments.size();
		int needed = switch (operator) {
			case "zoom", "geometry-type", "id", "pi", "e", "ln2", "feature-state", "all", "any", "concat", "coalesce" -> 0;
			case "==", "!=", "<", "<=", ">", ">=", "in", "index-of", "at", "slice", "/", "%", "^" -> 2;
			case "case", "rgb" -> 3;
			case "rgba" -> 4;
			default -> 1;
		};
		if (count < needed) {
			throw new Unsupported(operator + " with too few arguments");
		}
		Expression first = count > 0 ? arguments.get(0) : null;
		Expression second = count > 1 ? arguments.get(1) : null;
		if (UNARY.containsKey(operator)) {
			DoubleUnaryOperator function = UNARY.get(operator);
			return scope -> first.evaluate(scope) instanceof Double value ? function.applyAsDouble(value) : null;
		}
		if (ARITHMETIC.containsKey(operator)) {
			return arithmetic(operator, arguments);
		}
		return switch (operator) {
			case "zoom" -> Scope::zoom;
			case "pi" -> Expression.constant(Math.PI);
			case "e" -> Expression.constant(Math.E);
			case "ln2" -> Expression.constant(Math.log(2));
			case "feature-state" -> Expression.constant(null);
			case "id" -> scope -> scope.feature().id();
			case "geometry-type" -> scope -> scope.feature().type().styleName;
			case "get" -> scope -> scope.feature() == null ? null : scope.feature().get(first.text(scope));
			case "has" -> scope -> scope.feature() != null && scope.feature().get(first.text(scope)) != null;
			case "!" -> scope -> !first.truth(scope);
			case "==" -> scope -> Objects.equals(first.evaluate(scope), second.evaluate(scope));
			case "!=" -> scope -> !Objects.equals(first.evaluate(scope), second.evaluate(scope));
			case "<", "<=", ">", ">=" -> scope -> compare(operator, first.evaluate(scope), second.evaluate(scope));
			case "all" -> scope -> arguments.stream().allMatch(each -> each.truth(scope));
			case "any" -> scope -> arguments.stream().anyMatch(each -> each.truth(scope));
			case "case" -> scope -> {
				for (int i = 0; i + 1 < count; i += 2) {
					if (arguments.get(i).truth(scope)) {
						return arguments.get(i + 1).evaluate(scope);
					}
				}
				return arguments.get(count - 1).evaluate(scope);
			};
			case "coalesce" -> scope -> firstOf(arguments, scope, Objects::nonNull);
			case "to-number" -> scope -> {
				for (Expression each : arguments) {
					Double number = toNumber(each.evaluate(scope));
					if (number != null) {
						return number;
					}
				}
				return null;
			};
			case "to-string" -> first::text;
			case "to-boolean" -> first::truth;
			case "to-color" -> scope -> {
				for (Expression each : arguments) {
					StyleColor color = each.color(scope);
					if (color != null) {
						return color;
					}
				}
				return null;
			};
			case "string" -> scope -> firstOf(arguments, scope, String.class::isInstance);
			case "number" -> scope -> firstOf(arguments, scope, Double.class::isInstance);
			case "boolean" -> scope -> firstOf(arguments, scope, Boolean.class::isInstance);
			// Its type may come first: ["array", "number", 2, …].
			case "array" -> arguments.get(count - 1);
			case "image" -> first;
			case "typeof" -> scope -> switch (first.evaluate(scope)) {
				case null -> "null";
				case Double ignored -> "number";
				case Boolean ignored -> "boolean";
				case StyleColor ignored -> "color";
				case List<?> ignored -> "array";
				default -> "string";
			};
			case "concat" -> scope -> join(arguments, scope);
			case "upcase" -> scope -> first.text(scope).toUpperCase(Locale.ROOT);
			case "downcase" -> scope -> first.text(scope).toLowerCase(Locale.ROOT);
			case "length" -> scope -> first.evaluate(scope) instanceof List<?> list ? (double) list.size() : (double) first.text(scope).length();
			case "at" -> scope -> second.evaluate(scope) instanceof List<?> list && first.evaluate(scope) instanceof Double index
					&& index >= 0 && index < list.size() ? list.get(index.intValue()) : null;
			case "in" -> scope -> second.evaluate(scope) instanceof List<?> list ? list.contains(first.evaluate(scope))
					: second.text(scope).contains(first.text(scope));
			case "index-of" -> scope -> second.evaluate(scope) instanceof List<?> list ? (double) list.indexOf(first.evaluate(scope))
					: (double) second.text(scope).indexOf(first.text(scope));
			case "slice" -> scope -> slice(first.evaluate(scope), (int) second.number(scope, 0),
					count > 2 ? (int) arguments.get(2).number(scope, Integer.MAX_VALUE) : Integer.MAX_VALUE);
			case "rgb", "rgba" -> scope -> new StyleColor(first.number(scope, 0) / 255, second.number(scope, 0) / 255,
					arguments.get(2).number(scope, 0) / 255, count > 3 ? arguments.get(3).number(scope, 1) : 1);
			default -> throw new Unsupported("the operator " + operator);
		};
	}

	private static Expression arithmetic(String operator, List<Expression> arguments) {
		DoubleBinaryOperator function = ARITHMETIC.get(operator);
		return scope -> {
			Double result = null;
			for (Expression each : arguments) {
				if (!(each.evaluate(scope) instanceof Double value)) {
					return null;
				}
				result = result == null ? value : (Double) function.applyAsDouble(result, value);
			}
			return arguments.size() == 1 && operator.equals("-") ? (Double) (-result) : result;
		};
	}

	private static Object firstOf(List<Expression> arguments, Scope scope, java.util.function.Predicate<Object> wanted) {
		for (Expression each : arguments) {
			Object value = each.evaluate(scope);
			if (wanted.test(value)) {
				return value;
			}
		}
		return null;
	}

	private static String join(List<Expression> texts, Scope scope) {
		StringBuilder joined = new StringBuilder();
		texts.forEach(text -> joined.append(text.text(scope)));
		return joined.toString();
	}

	private static Object slice(Object value, int from, int to) {
		int length = value instanceof List<?> list ? list.size() : Expression.asText(value).length();
		int start = Math.clamp(from < 0 ? length + from : from, 0, length);
		int end = Math.clamp(to < 0 ? length + to : to, start, length);
		return value instanceof List<?> list ? list.subList(start, end) : Expression.asText(value).substring(start, end);
	}

	private static Double toNumber(Object value) {
		return switch (value) {
			case null -> 0.0;
			case Double number -> number;
			case Boolean truth -> truth ? 1.0 : 0.0;
			case String text -> {
				try {
					yield text.isBlank() ? (Double) 0.0 : Double.valueOf(text.strip());
				} catch (NumberFormatException e) {
					yield null;
				}
			}
			default -> null;
		};
	}

	/** Compares two numbers or two strings; anything else is false. */
	static boolean compare(String operator, Object a, Object b) {
		int order;
		if (a instanceof Double x && b instanceof Double y) {
			order = Double.compare(x, y);
		} else if (a instanceof String x && b instanceof String y) {
			order = x.compareTo(y);
		} else {
			return false;
		}
		return switch (operator) {
			case "<" -> order < 0;
			case "<=" -> order <= 0;
			case ">" -> order > 0;
			default -> order >= 0;
		};
	}

	/** Pairs of an input and its output from {@code start} on. */
	private static Expression stops(JsonArray json, int start, double base, Expression input, Map<String, Expression> variables) {
		int count = (json.size() - start) / 2;
		if (count < 1) {
			throw new Unsupported("no stops");
		}
		double[] inputs = new double[count];
		List<Expression> outputs = new ArrayList<>();
		for (int i = 0; i < count; i++) {
			inputs[i] = json.get(start + 2 * i).getAsDouble();
			outputs.add(argument(json.get(start + 2 * i + 1), variables));
		}
		return scope -> input.evaluate(scope) instanceof Double value ? Expression.atStops(value, base, inputs, outputs, scope) : null;
	}

	private static Expression steps(JsonArray json, Expression input, Map<String, Expression> variables) {
		int count = (json.size() - 1) / 2;
		double[] inputs = new double[count];
		Arrays.fill(inputs, Double.NEGATIVE_INFINITY);
		List<Expression> outputs = new ArrayList<>();
		outputs.add(argument(json.get(2), variables));
		for (int i = 1; i < count; i++) {
			inputs[i] = json.get(1 + 2 * i).getAsDouble();
			outputs.add(argument(json.get(2 + 2 * i), variables));
		}
		return scope -> input.evaluate(scope) instanceof Double value ? Expression.atStops(value, Double.NaN, inputs, outputs, scope) : null;
	}

	private static Expression match(JsonArray json, Map<String, Expression> variables) {
		Expression input = argument(json.get(1), variables);
		Map<Object, Expression> outputs = new HashMap<>();
		for (int i = 2; i + 1 < json.size(); i += 2) {
			Expression output = argument(json.get(i + 1), variables);
			Object label = Expression.literal(json.get(i));
			for (Object each : label instanceof List<?> labels ? labels : List.of(label)) {
				outputs.putIfAbsent(each, output);
			}
		}
		Expression otherwise = argument(json.get(json.size() - 1), variables);
		return scope -> outputs.getOrDefault(input.evaluate(scope), otherwise).evaluate(scope);
	}
}
