package com.alpsbte.pantograph.tiles.vector;

import com.alpsbte.pantograph.tiles.TileKey;
import com.alpsbte.pantograph.tiles.TileSource;
import com.alpsbte.pantograph.tiles.vector.Expression.Scope;
import com.alpsbte.pantograph.tiles.vector.MapStyle.Layer;
import com.alpsbte.pantograph.tiles.vector.VectorTile.Feature;
import com.alpsbte.pantograph.tiles.vector.VectorTile.Geometry;
import com.alpsbte.pantograph.tiles.vector.VectorTile.GeometryType;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Draws the areas and lines of a map tile; {@link LabelPainter} adds the texts.
 *
 * <p>MapLibre's tiles are 512 pixels wide, the map's 256, so a tile of the map is a quarter of a vector tile one zoom
 * further out, or a smaller part of one of the deepest zoom.
 */
final class TilePainter {

	/** Side of the image: more pixels than the 256 a tile is meant to have, so it is sharp between the zoom levels too. */
	static final int SIZE = 384;
	/** Image pixels per pixel of the style. */
	static final double SCALE = (double) SIZE / TileSource.TILE_SIZE;

	/** Finer lines would fade away. */
	private static final double MIN_LINE = 1.1;

	/** What lines are drawn alike with; {@code dash} is in image pixels, or null. */
	private record Pen(int color, double width, List<Double> dash, int cap, int join) {}

	/** Where a vector tile's 0..1 is in the image. */
	record Placement(double left, double top, double size) {

		static Placement of(TileKey data, TileKey tile) {
			double size = SIZE * Math.pow(2, tile.z() - data.z());
			return new Placement(data.x() * size - (double) tile.x() * SIZE, data.y() * size - (double) tile.y() * SIZE, size);
		}

		double x(float x) {
			return this.left + x * this.size;
		}

		double y(float y) {
			return this.top + y * this.size;
		}

		/** Whether a geometry comes within {@code margin} of the image. */
		boolean shows(Geometry geometry, double margin) {
			float[] bounds = geometry.bounds();
			return this.x(bounds[2]) >= -margin && this.x(bounds[0]) <= SIZE + margin
					&& this.y(bounds[3]) >= -margin && this.y(bounds[1]) <= SIZE + margin;
		}
	}

	private TilePainter() {}

	/** The style's zoom at a tile of the map. */
	static double styleZoom(TileKey tile) {
		return Math.max(0, tile.z() - 1);
	}

	static BufferedImage paint(MapStyle style, TileKey tile, TileKey dataKey, VectorTile data) {
		BufferedImage image = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_ARGB);
		Graphics2D graphics = image.createGraphics();
		graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
		graphics.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
		double zoom = styleZoom(tile);
		Placement placement = Placement.of(dataKey, tile);
		for (Layer layer : style.layers()) {
			if (!layer.visibleAt(zoom)) {
				continue;
			}
			switch (layer.type()) {
				case BACKGROUND -> {
					graphics.setColor(new Color(layer.color("background-color", "background-opacity", new Scope(zoom, null), 0), true));
					graphics.fillRect(0, 0, SIZE, SIZE);
				}
				case FILL -> fill(graphics, layer, zoom, data, placement);
				case LINE -> lines(graphics, layer, zoom, data, placement);
				case SYMBOL -> {}
			}
		}
		graphics.dispose();
		return image;
	}

	private static void fill(Graphics2D graphics, Layer layer, double zoom, VectorTile data, Placement placement) {
		Map<Integer, Path2D> areas = new LinkedHashMap<>();
		Map<Integer, Path2D> outlines = new LinkedHashMap<>();
		for (Feature feature : data.features(layer.sourceLayer())) {
			if (feature.type() != GeometryType.POLYGON) {
				continue;
			}
			Scope scope = new Scope(zoom, feature);
			if (!layer.filter().truth(scope) || !placement.shows(feature.geometry(), 1)) {
				continue;
			}
			int color = layer.color("fill-color", "fill-opacity", scope, 0xFF000000);
			if (color != 0) {
				// Holes run the other way round than the areas they are in.
				add(areas.computeIfAbsent(color, any -> new Path2D.Double(Path2D.WIND_NON_ZERO)), feature.geometry(), placement);
			}
			int outline = layer.color("fill-outline-color", "fill-opacity", scope, 0);
			if (outline != 0) {
				add(outlines.computeIfAbsent(outline, any -> new Path2D.Double()), feature.geometry(), placement);
			}
		}
		areas.forEach((color, area) -> {
			graphics.setColor(new Color(color, true));
			graphics.fill(area);
		});
		graphics.setStroke(new BasicStroke(1));
		outlines.forEach((color, outline) -> {
			graphics.setColor(new Color(color, true));
			graphics.draw(outline);
		});
	}

	private static void add(Path2D path, Geometry geometry, Placement placement) {
		for (float[] ring : geometry.parts()) {
			path.moveTo(placement.x(ring[0]), placement.y(ring[1]));
			for (int i = 2; i + 1 < ring.length; i += 2) {
				path.lineTo(placement.x(ring[i]), placement.y(ring[i + 1]));
			}
			path.closePath();
		}
	}

	private static void lines(Graphics2D graphics, Layer layer, double zoom, VectorTile data, Placement placement) {
		Map<Pen, List<Piece>> strokes = new LinkedHashMap<>();
		for (Feature feature : data.features(layer.sourceLayer())) {
			if (feature.type() != GeometryType.LINE && feature.type() != GeometryType.POLYGON) {
				continue;
			}
			Scope scope = new Scope(zoom, feature);
			if (!layer.filter().truth(scope)) {
				continue;
			}
			double width = layer.number("line-width", scope, 1) * SCALE;
			double gap = layer.number("line-gap-width", scope, 0) * SCALE;
			if (width <= 0) {
				continue;
			}
			width = Math.max(width, MIN_LINE);
			double reach = gap / 2 + width + 1;
			if (!placement.shows(feature.geometry(), reach)) {
				continue;
			}
			int color = layer.color("line-color", "line-opacity", scope, 0xFF000000);
			if (color == 0) {
				continue;
			}
			double lineWidth = width;
			double[] dash = layer.numbers("line-dasharray", scope, null);
			List<Double> dashes = dash == null || java.util.Arrays.stream(dash).sum() <= 0 ? null
					: java.util.Arrays.stream(dash).mapToObj(part -> Math.max(0, part) * lineWidth).toList();
			Pen pen = new Pen(color, width, dashes, cap(layer.text("line-cap", scope, "butt")), join(layer.text("line-join", scope, "miter")));
			List<Piece> pieces = strokes.computeIfAbsent(pen, any -> new ArrayList<>());
			double shift = gap > 0 ? (gap + width) / 2 : 0;
			for (float[] line : feature.geometry().parts()) {
				double[] points = new double[line.length];
				for (int i = 0; i + 1 < line.length; i += 2) {
					points[i] = placement.x(line[i]);
					points[i + 1] = placement.y(line[i + 1]);
				}
				double offset = layer.number("line-offset", scope, 0) * SCALE;
				if (shift > 0) {
					clip(shifted(points, offset - shift), reach, pieces);
					clip(shifted(points, offset + shift), reach, pieces);
				} else {
					clip(offset == 0 ? points : shifted(points, offset), reach, pieces);
				}
			}
		}
		strokes.forEach((pen, pieces) -> stroke(graphics, pen, pieces));
	}

	private static void stroke(Graphics2D graphics, Pen pen, List<Piece> pieces) {
		graphics.setColor(new Color(pen.color(), true));
		if (pen.dash() == null) {
			Path2D path = new Path2D.Double();
			pieces.forEach(piece -> piece.addTo(path));
			graphics.setStroke(new BasicStroke((float) pen.width(), pen.cap(), pen.join(), 4));
			graphics.draw(path);
			return;
		}
		float[] dash = new float[pen.dash().size()];
		double period = 0;
		for (int i = 0; i < dash.length; i++) {
			dash[i] = pen.dash().get(i).floatValue();
			period += dash[i];
		}
		if (dash.length % 2 == 1) {
			period *= 2;
		}
		for (Piece piece : pieces) {
			Path2D path = new Path2D.Double();
			piece.addTo(path);
			// Goes on where the part cut off before it ends, so the dashes match the next tile's.
			graphics.setStroke(new BasicStroke((float) pen.width(), pen.cap(), pen.join(), 4, dash, (float) (piece.start() % period)));
			graphics.draw(path);
		}
	}

	/** Part of a line; {@code start} is how far along the whole line it begins. */
	private record Piece(List<double[]> points, double start) {

		void addTo(Path2D path) {
			path.moveTo(this.points.getFirst()[0], this.points.getFirst()[1]);
			this.points.stream().skip(1).forEach(point -> path.lineTo(point[0], point[1]));
		}
	}

	/** Keeps the segments of a line near the image: deep in, a tile's lines are far longer than what shows of them. */
	private static void clip(double[] line, double margin, List<Piece> pieces) {
		List<double[]> current = null;
		double start = 0;
		double along = 0;
		for (int i = 0; i + 3 < line.length; i += 2) {
			double x0 = line[i];
			double y0 = line[i + 1];
			double dx = line[i + 2] - x0;
			double dy = line[i + 3] - y0;
			double length = Math.hypot(dx, dy);
			double from = 0;
			double to = 1;
			double[][] sides = {{-dx, x0 + margin}, {dx, SIZE + margin - x0}, {-dy, y0 + margin}, {dy, SIZE + margin - y0}};
			for (double[] side : sides) {
				if (side[0] == 0) {
					if (side[1] < 0) {
						to = -1;
					}
				} else if (side[0] < 0) {
					from = Math.max(from, side[1] / side[0]);
				} else {
					to = Math.min(to, side[1] / side[0]);
				}
			}
			if (from <= to) {
				if (current == null || from > 0) {
					current = new ArrayList<>();
					current.add(new double[] {x0 + dx * from, y0 + dy * from});
					start = along + length * from;
					pieces.add(new Piece(current, start));
				}
				current.add(new double[] {x0 + dx * to, y0 + dy * to});
				if (to < 1) {
					current = null;
				}
			} else {
				current = null;
			}
			along += length;
		}
	}

	/** The line moved sideways, to the right in its direction. */
	private static double[] shifted(double[] line, double offset) {
		double[] moved = new double[line.length];
		int last = line.length - 2;
		for (int i = 0; i <= last; i += 2) {
			int before = Math.max(0, i - 2);
			int after = Math.min(last, i + 2);
			double dx = line[after] - line[before];
			double dy = line[after + 1] - line[before + 1];
			double length = Math.max(1e-6, Math.hypot(dx, dy));
			moved[i] = line[i] - dy / length * offset;
			moved[i + 1] = line[i + 1] + dx / length * offset;
		}
		return moved;
	}

	private static int cap(String name) {
		return switch (name) {
			case "round" -> BasicStroke.CAP_ROUND;
			case "square" -> BasicStroke.CAP_SQUARE;
			default -> BasicStroke.CAP_BUTT;
		};
	}

	private static int join(String name) {
		return switch (name) {
			case "round" -> BasicStroke.JOIN_ROUND;
			case "bevel" -> BasicStroke.JOIN_BEVEL;
			default -> BasicStroke.JOIN_MITER;
		};
	}
}
