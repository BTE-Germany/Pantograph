package com.alpsbte.pantograph.tiles.vector;

import com.alpsbte.pantograph.tiles.TileKey;
import com.alpsbte.pantograph.tiles.vector.Expression.Scope;
import com.alpsbte.pantograph.tiles.vector.Glyphs.Glyph;
import com.alpsbte.pantograph.tiles.vector.Icons.Icon;
import com.alpsbte.pantograph.tiles.vector.MapStyle.Layer;
import com.alpsbte.pantograph.tiles.vector.MapStyle.LayerType;
import com.alpsbte.pantograph.tiles.vector.TilePainter.Placement;
import com.alpsbte.pantograph.tiles.vector.VectorTile.Feature;
import com.alpsbte.pantograph.tiles.vector.VectorTile.GeometryType;
import java.awt.AlphaComposite;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Writes the texts and icons on a map tile, leaving out those that would cover more important ones.
 *
 * <p>Each tile is drawn on its own, but a label may reach across several: all labels within {@link #MARGIN} are placed,
 * in an order that is the same for every tile, so neighbouring tiles agree on which are there.
 */
final class LabelPainter {

	/** Image pixels around the tile in which labels are placed too. */
	static final double MARGIN = 256 * TilePainter.SCALE;

	private static final double SCALE = TilePainter.SCALE;
	private static final int SIZE = TilePainter.SIZE;
	/** Where a line of text is, relative to its glyphs' tops; as in MapLibre. */
	private static final double BASELINE = -17;
	/** Largest turn from one glyph to the next along a line. */
	private static final double MAX_TURN = Math.toRadians(35);
	private static final double UNRANKED = 1e6;

	/** A glyph of a laid out text, in the glyphs' units relative to the anchor. */
	private record Letter(Glyph glyph, double x, double y) {}

	/** @param box left, top, right, bottom */
	private record TextBlock(List<Letter> letters, double[] box) {}

	/** A glyph on the image, turned around {@code originX}, {@code originY}. */
	private record Ink(Glyph glyph, double originX, double originY, double x, double y, double angle) {}

	/** An icon on the image. */
	private record Picture(BufferedImage image, double left, double top, double width, double height, double opacity) {}

	/**
	 * A text and icon that would like to be on the map.
	 *
	 * @param order   what decides who comes first, the most important first
	 * @param boxes   the area it takes: left, top, right, bottom each
	 * @param scale   image pixels per unit of the glyphs
	 * @param spacing distance to keep from the same text of the same layer
	 */
	private record Label(double[] order, int layer, String text, double x, double y, List<double[]> boxes, boolean overlaps, double spacing,
			List<Ink> ink, Picture picture, double scale, int color, int haloColor, double haloWidth, double haloBlur) {}

	private final MapStyle style;
	private final Glyphs glyphs;
	private final Icons icons;
	private final double zoom;
	private final List<Label> labels = new ArrayList<>();

	private LabelPainter(MapStyle style, Glyphs glyphs, Icons icons, double zoom) {
		this.style = style;
		this.glyphs = glyphs;
		this.icons = icons;
		this.zoom = zoom;
	}

	/** @param data the vector tiles that come within {@link #MARGIN} of the image */
	static void paint(BufferedImage image, MapStyle style, Glyphs glyphs, Icons icons, TileKey tile, Map<TileKey, VectorTile> data)
			throws IOException, InterruptedException {
		LabelPainter painter = new LabelPainter(style, glyphs, icons, TilePainter.styleZoom(tile));
		for (Map.Entry<TileKey, VectorTile> entry : data.entrySet()) {
			painter.collect(entry.getKey(), entry.getValue(), Placement.of(entry.getKey(), tile));
		}
		painter.draw(image);
	}

	// Which labels there could be

	private void collect(TileKey dataKey, VectorTile data, Placement placement) throws IOException, InterruptedException {
		for (int i = 0; i < this.style.layers().size(); i++) {
			Layer layer = this.style.layers().get(i);
			if (layer.type() != LayerType.SYMBOL || !layer.visibleAt(this.zoom)) {
				continue;
			}
			for (Feature feature : data.features(layer.sourceLayer())) {
				Scope scope = new Scope(this.zoom, feature);
				if (layer.filter().truth(scope) && placement.shows(feature.geometry(), MARGIN)) {
					this.collect(layer, i, scope, dataKey, placement);
				}
			}
		}
	}

	private void collect(Layer layer, int layerIndex, Scope scope, TileKey dataKey, Placement placement) throws IOException, InterruptedException {
		Feature feature = scope.feature();
		String text = switch (layer.text("text-transform", scope, "none")) {
			case "uppercase" -> layer.text("text-field", scope, "").toUpperCase(Locale.ROOT);
			case "lowercase" -> layer.text("text-field", scope, "").toLowerCase(Locale.ROOT);
			default -> layer.text("text-field", scope, "");
		};
		text = text.strip();
		String iconName = layer.text("icon-image", scope, "");
		Icon icon = iconName.isEmpty() ? null : this.icons.icon(iconName);
		if (text.isEmpty() && icon == null) {
			return;
		}
		String placementName = layer.text("symbol-placement", scope, "point");
		boolean alongLine = !placementName.equals("point") && feature.type() != GeometryType.POINT;
		boolean turned = alongLine && !layer.text("text-rotation-alignment", scope, "auto").equals("viewport");
		double spacing = layer.number("symbol-spacing", scope, 250) * SCALE;
		double scale = layer.number("text-size", scope, 16) * SCALE / Glyphs.SIZE;
		TextBlock block = this.lay(layer, scope, text, alongLine);
		double[] order = {-layerIndex, layer.number("symbol-sort-key", scope, 0), feature.get("rank") instanceof Double rank ? rank : UNRANKED,
				dataKey.x(), dataKey.y(), feature.index, 0};

		int anchor = 0;
		for (float[] part : feature.geometry().parts()) {
			if (!alongLine) {
				double[] at = pointOf(feature.type(), part);
				this.offer(layer, layerIndex, scope, order, anchor++, text, block, icon, scale, 0, at, placement);
				if (feature.type() != GeometryType.POINT) {
					break;
				}
				continue;
			}
			Line line = new Line(part, placement);
			double width = turned ? (block.box()[2] - block.box()[0]) * scale : 0;
			if (line.length() < width || line.length() == 0) {
				continue;
			}
			int count = placementName.equals("line-center") ? 1 : Math.max(1, (int) (line.length() / spacing));
			for (int i = 0; i < count; i++) {
				double along = (i + 0.5) * line.length() / count;
				anchor++;
				double[] at = line.at(along);
				// Tiles overlap: the one the anchor is in has the label.
				double x = (at[0] - placement.left()) / placement.size();
				double y = (at[1] - placement.top()) / placement.size();
				if (turned && icon == null) {
					if (inTile(x, y) && near(at[0], at[1])) {
						this.offerAlong(layer, layerIndex, scope, order, anchor, text, block, scale, spacing, line, along);
					}
				} else {
					this.offer(layer, layerIndex, scope, order, anchor, text, block, icon, scale, spacing, new double[] {x, y}, placement);
				}
			}
		}
	}

	private static boolean inTile(double x, double y) {
		return x >= 0 && x < 1 && y >= 0 && y < 1;
	}

	private static boolean near(double x, double y) {
		return x >= -MARGIN && y >= -MARGIN && x <= SIZE + MARGIN && y <= SIZE + MARGIN;
	}

	/** Where an area's or line's label goes if it isn't along it. */
	private static double[] pointOf(GeometryType type, float[] part) {
		if (type != GeometryType.POLYGON) {
			return new double[] {part[0], part[1]};
		}
		double area = 0;
		double x = 0;
		double y = 0;
		for (int i = 0; i + 3 < part.length; i += 2) {
			double cross = (double) part[i] * part[i + 3] - (double) part[i + 2] * part[i + 1];
			area += cross;
			x += (part[i] + part[i + 2]) * cross;
			y += (part[i + 1] + part[i + 3]) * cross;
		}
		return area == 0 ? new double[] {part[0], part[1]} : new double[] {x / (3 * area), y / (3 * area)};
	}

	/** An upright label at a point, 0..1 in its vector tile. */
	private void offer(Layer layer, int layerIndex, Scope scope, double[] order, int anchor, String text, TextBlock block, Icon icon, double scale,
			double spacing, double[] at, Placement placement) {
		double x = placement.left() + at[0] * placement.size();
		double y = placement.top() + at[1] * placement.size();
		if (!inTile(at[0], at[1]) || !near(x, y)) {
			return;
		}
		double[] translate = layer.numbers("text-translate", scope, new double[] {0, 0});
		double textX = x + translate[0] * SCALE;
		double textY = y + translate[1] * SCALE;
		List<double[]> boxes = new ArrayList<>();
		double[] textBox = {textX + block.box()[0] * scale, textY + block.box()[1] * scale, textX + block.box()[2] * scale, textY + block.box()[3] * scale};
		if (!block.letters().isEmpty()) {
			boxes.add(grown(textBox, layer.number("text-padding", scope, 2) * SCALE));
		}
		Picture picture = null;
		if (icon != null) {
			picture = place(layer, scope, icon, x, y, block.letters().isEmpty() ? null : textBox);
			boxes.add(grown(new double[] {picture.left(), picture.top(), picture.left() + picture.width(), picture.top() + picture.height()}, 2 * SCALE));
		}
		List<Ink> ink = block.letters().stream().filter(letter -> letter.glyph().field() != null)
				.map(letter -> new Ink(letter.glyph(), textX, textY, letter.x(), letter.y(), 0)).toList();
		this.add(layer, layerIndex, scope, order, anchor, text, x, y, boxes, spacing, ink, picture, scale);
	}

	private static Picture place(Layer layer, Scope scope, Icon icon, double x, double y, double[] textBox) {
		double size = layer.number("icon-size", scope, 1) * SCALE / icon.ratio();
		double width = icon.image().getWidth() * size;
		double height = icon.image().getHeight() * size;
		double left = x - width / 2;
		double top = y - height / 2;
		String fit = layer.text("icon-text-fit", scope, "none");
		if (textBox != null && !fit.equals("none")) {
			double[] padding = layer.numbers("icon-text-fit-padding", scope, new double[] {0, 0, 0, 0}); // top, right, bottom, left
			if (!fit.equals("height")) {
				left = textBox[0] - padding[3] * SCALE;
				width = textBox[2] + padding[1] * SCALE - left;
			}
			if (!fit.equals("width")) {
				top = textBox[1] - padding[0] * SCALE;
				height = textBox[3] + padding[2] * SCALE - top;
			}
		}
		return new Picture(icon.image(), left, top, width, height, Math.clamp(layer.number("icon-opacity", scope, 1), 0, 1));
	}

	/** A label that follows a line. */
	private void offerAlong(Layer layer, int layerIndex, Scope scope, double[] order, int anchor, String text, TextBlock block, double scale,
			double spacing, Line line, double along) {
		double left = block.box()[0] * scale;
		double right = block.box()[2] * scale;
		if (along + left < 0 || along + right > line.length()) {
			return;
		}
		// Never upside down.
		boolean backwards = line.at(along + left)[0] > line.at(along + right)[0];
		double padding = layer.number("text-padding", scope, 2) * SCALE;
		double half = (block.box()[3] - block.box()[1]) * scale / 2;
		List<Ink> ink = new ArrayList<>();
		List<double[]> boxes = new ArrayList<>();
		double before = Double.NaN;
		for (Letter letter : block.letters()) {
			double middle = (letter.x() + letter.glyph().advance() / 2.0) * scale;
			double[] at = line.at(backwards ? along - middle : along + middle);
			double angle = backwards ? at[2] + Math.PI : at[2];
			if (!Double.isNaN(before) && Math.abs(Math.IEEEremainder(angle - before, 2 * Math.PI)) > MAX_TURN) {
				return;
			}
			before = angle;
			boxes.add(new double[] {at[0] - half - padding, at[1] - half - padding, at[0] + half + padding, at[1] + half + padding});
			if (letter.glyph().field() != null) {
				ink.add(new Ink(letter.glyph(), at[0], at[1], -letter.glyph().advance() / 2.0, letter.y(), angle));
			}
		}
		double[] center = line.at(along);
		this.add(layer, layerIndex, scope, order, anchor, text, center[0], center[1], boxes, spacing, ink, null, scale);
	}

	private void add(Layer layer, int layerIndex, Scope scope, double[] order, int anchor, String text, double x, double y, List<double[]> boxes,
			double spacing, List<Ink> ink, Picture picture, double scale) {
		double[] ownOrder = order.clone();
		ownOrder[ownOrder.length - 1] = anchor;
		boolean overlaps = layer.flag(ink.isEmpty() ? "icon-allow-overlap" : "text-allow-overlap", scope);
		this.labels.add(new Label(ownOrder, layerIndex, text, x, y, boxes, overlaps, spacing / 2, ink, picture, scale,
				layer.color("text-color", "text-opacity", scope, 0xFF000000), layer.color("text-halo-color", "text-opacity", scope, 0),
				layer.number("text-halo-width", scope, 0) * SCALE, layer.number("text-halo-blur", scope, 0) * SCALE));
	}

	private static double[] grown(double[] box, double by) {
		return new double[] {box[0] - by, box[1] - by, box[2] + by, box[3] + by};
	}

	// Laying out text

	/** The text's glyphs around its anchor: in one line if it follows one, else broken where it gets too wide. */
	private TextBlock lay(Layer layer, Scope scope, String text, boolean alongLine) throws IOException, InterruptedException {
		List<String> fonts = layer.fonts(scope);
		double letterSpacing = layer.number("text-letter-spacing", scope, 0) * Glyphs.SIZE;
		double maxWidth = alongLine ? Double.MAX_VALUE : layer.number("text-max-width", scope, 10) * Glyphs.SIZE;
		double lineHeight = layer.number("text-line-height", scope, 1.2) * Glyphs.SIZE;
		if (text.isEmpty()) {
			return new TextBlock(List.of(), new double[4]);
		}

		List<List<Glyph>> lines = new ArrayList<>();
		for (String paragraph : (alongLine ? text.replace('\n', ' ') : text).split("\n")) {
			List<List<Glyph>> words = new ArrayList<>();
			for (String word : paragraph.strip().split("\\s+")) {
				List<Glyph> glyphs = new ArrayList<>();
				for (int character : word.codePoints().toArray()) {
					Glyph glyph = this.glyphs.glyph(fonts, character);
					if (glyph != null) {
						glyphs.add(glyph);
					}
				}
				words.add(glyphs);
			}
			Glyph space = this.glyphs.glyph(fonts, ' ');
			double spaceWidth = space == null ? 0 : space.advance() + letterSpacing;
			double total = -spaceWidth;
			for (List<Glyph> word : words) {
				total += width(word, letterSpacing) + spaceWidth;
			}
			// Lines of about the same width, instead of a last one with what is left.
			double target = total / Math.max(1, Math.ceil(total / maxWidth));
			List<Glyph> line = new ArrayList<>();
			double lineWidth = 0;
			for (List<Glyph> word : words) {
				double wordWidth = width(word, letterSpacing);
				if (!line.isEmpty() && (lineWidth + spaceWidth + wordWidth / 2 > target || lineWidth + spaceWidth + wordWidth > maxWidth)) {
					lines.add(line);
					line = new ArrayList<>();
					lineWidth = 0;
				} else if (!line.isEmpty() && space != null) {
					line.add(space);
					lineWidth += spaceWidth;
				}
				line.addAll(word);
				lineWidth += wordWidth;
			}
			lines.add(line);
		}

		String anchor = alongLine ? "center" : layer.text("text-anchor", scope, "center");
		double alignX = anchor.contains("left") ? 0 : anchor.contains("right") ? 1 : 0.5;
		double alignY = anchor.contains("top") ? 0 : anchor.contains("bottom") ? 1 : 0.5;
		double justify = switch (layer.text("text-justify", scope, "center")) {
			case "left" -> 0;
			case "right" -> 1;
			case "auto" -> alignX;
			default -> 0.5;
		};
		double[] offset = layer.numbers("text-offset", scope, new double[] {0, 0});
		double blockWidth = lines.stream().mapToDouble(line -> width(line, letterSpacing)).max().orElse(0);
		double blockHeight = lines.size() * lineHeight;
		double left = offset[0] * Glyphs.SIZE - alignX * blockWidth;
		double top = offset[1] * Glyphs.SIZE - alignY * blockHeight;
		List<Letter> letters = new ArrayList<>();
		for (int i = 0; i < lines.size(); i++) {
			double x = left + (blockWidth - width(lines.get(i), letterSpacing)) * justify;
			double y = top + (i + 0.5) * lineHeight + BASELINE;
			for (Glyph glyph : lines.get(i)) {
				letters.add(new Letter(glyph, x, y));
				x += glyph.advance() + letterSpacing;
			}
		}
		return new TextBlock(letters, new double[] {left, top, left + blockWidth, top + blockHeight});
	}

	private static double width(List<Glyph> glyphs, double letterSpacing) {
		double width = 0;
		for (Glyph glyph : glyphs) {
			width += glyph.advance() + letterSpacing;
		}
		return glyphs.isEmpty() ? 0 : width - letterSpacing;
	}

	/** A line on the image that can be walked along. */
	private static final class Line {
		private final double[] x;
		private final double[] y;
		/** How far along the line each point is. */
		private final double[] along;

		Line(float[] part, Placement placement) {
			int count = part.length / 2;
			this.x = new double[count];
			this.y = new double[count];
			this.along = new double[count];
			for (int i = 0; i < count; i++) {
				this.x[i] = placement.x(part[2 * i]);
				this.y[i] = placement.y(part[2 * i + 1]);
				this.along[i] = i == 0 ? 0 : this.along[i - 1] + Math.hypot(this.x[i] - this.x[i - 1], this.y[i] - this.y[i - 1]);
			}
		}

		double length() {
			return this.along[this.along.length - 1];
		}

		/** Position and direction there: x, y, angle. */
		double[] at(double distance) {
			int found = java.util.Arrays.binarySearch(this.along, distance);
			int next = Math.clamp(found < 0 ? -found - 1 : found + 1, 1, this.along.length - 1);
			while (next < this.along.length - 1 && this.along[next] == this.along[next - 1]) {
				next++;
			}
			double segment = this.along[next] - this.along[next - 1];
			double t = segment == 0 ? 0 : (distance - this.along[next - 1]) / segment;
			double dx = this.x[next] - this.x[next - 1];
			double dy = this.y[next] - this.y[next - 1];
			return new double[] {this.x[next - 1] + dx * t, this.y[next - 1] + dy * t, Math.atan2(dy, dx)};
		}
	}

	// Which labels there are

	private List<Label> placed() {
		this.labels.sort(Comparator.comparing(Label::order, java.util.Arrays::compare));
		List<Label> placed = new ArrayList<>();
		for (Label label : this.labels) {
			if (label.overlaps() || placed.stream().noneMatch(other -> conflict(label, other))) {
				placed.add(label);
			}
		}
		return placed;
	}

	private static boolean conflict(Label label, Label other) {
		if (label.layer() == other.layer() && label.spacing() > 0 && label.text().equals(other.text())
				&& Math.hypot(label.x() - other.x(), label.y() - other.y()) < label.spacing()) {
			return true;
		}
		for (double[] a : label.boxes()) {
			for (double[] b : other.boxes()) {
				if (a[0] < b[2] && b[0] < a[2] && a[1] < b[3] && b[1] < a[3]) {
					return true;
				}
			}
		}
		return false;
	}

	// Drawing them

	private void draw(BufferedImage image) {
		int[] pixels = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
		// The most important last, on top.
		for (Label label : this.placed().reversed()) {
			if (label.boxes().stream().noneMatch(box -> box[2] > 0 && box[3] > 0 && box[0] < SIZE && box[1] < SIZE)) {
				continue;
			}
			if (label.picture() != null) {
				draw(image, label.picture());
			}
			double unit = Glyphs.PER_PIXEL / label.scale();
			if (label.haloColor() != 0 && label.haloWidth() > 0) {
				double edge = Math.max(0.05, Glyphs.EDGE - label.haloWidth() * unit);
				label.ink().forEach(ink -> draw(pixels, ink, label.scale(), label.haloColor(), edge, (0.7 + label.haloBlur()) * unit));
			}
			if (label.color() != 0) {
				label.ink().forEach(ink -> draw(pixels, ink, label.scale(), label.color(), Glyphs.EDGE, 0.7 * unit));
			}
		}
	}

	private static void draw(BufferedImage image, Picture picture) {
		int width = Math.max(1, (int) Math.round(picture.width()));
		int height = Math.max(1, (int) Math.round(picture.height()));
		// Halved until near its size: icons may be many times larger.
		BufferedImage icon = picture.image();
		while (icon.getWidth() > 2 * width || icon.getHeight() > 2 * height) {
			icon = resized(icon, Math.max(width, (icon.getWidth() + 1) / 2), Math.max(height, (icon.getHeight() + 1) / 2));
		}
		Graphics2D graphics = image.createGraphics();
		graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
		graphics.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, (float) picture.opacity()));
		graphics.drawImage(icon, (int) Math.round(picture.left()), (int) Math.round(picture.top()), width, height, null);
		graphics.dispose();
	}

	private static BufferedImage resized(BufferedImage image, int width, int height) {
		BufferedImage resized = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
		Graphics2D graphics = resized.createGraphics();
		graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
		graphics.drawImage(image, 0, 0, width, height, null);
		graphics.dispose();
		return resized;
	}

	/**
	 * Draws a glyph from its distance field.
	 *
	 * @param edge the field's value where the ink ends
	 * @param soft how far the ink fades to both sides of it
	 */
	private static void draw(int[] pixels, Ink ink, double scale, int argb, double edge, double soft) {
		Glyph glyph = ink.glyph();
		double left = ink.x() + glyph.left() - Glyphs.BORDER;
		double top = ink.y() - glyph.top() - Glyphs.BORDER;
		int columns = glyph.width() + 2 * Glyphs.BORDER;
		int rows = glyph.height() + 2 * Glyphs.BORDER;
		double cos = Math.cos(ink.angle());
		double sin = Math.sin(ink.angle());
		double minX = Double.MAX_VALUE;
		double minY = Double.MAX_VALUE;
		double maxX = -Double.MAX_VALUE;
		double maxY = -Double.MAX_VALUE;
		for (int corner = 0; corner < 4; corner++) {
			double x = (left + (corner & 1) * columns) * scale;
			double y = (top + (corner >> 1) * rows) * scale;
			double px = ink.originX() + x * cos - y * sin;
			double py = ink.originY() + x * sin + y * cos;
			minX = Math.min(minX, px);
			minY = Math.min(minY, py);
			maxX = Math.max(maxX, px);
			maxY = Math.max(maxY, py);
		}
		for (int py = Math.max(0, (int) Math.floor(minY)); py < Math.min(SIZE, Math.ceil(maxY)); py++) {
			for (int px = Math.max(0, (int) Math.floor(minX)); px < Math.min(SIZE, Math.ceil(maxX)); px++) {
				double dx = px + 0.5 - ink.originX();
				double dy = py + 0.5 - ink.originY();
				double value = glyph.at((dx * cos + dy * sin) / scale - left - 0.5, (dy * cos - dx * sin) / scale - top - 0.5);
				double t = Math.clamp((value - edge + soft) / (2 * soft), 0, 1);
				if (t > 0) {
					int index = py * SIZE + px;
					pixels[index] = over(pixels[index], argb, t * t * (3 - 2 * t));
				}
			}
		}
	}

	/** A colour drawn over another, covering {@code coverage} of the pixel. */
	private static int over(int under, int color, double coverage) {
		double alpha = (color >>> 24) / 255.0 * coverage;
		double underAlpha = (under >>> 24) / 255.0 * (1 - alpha);
		double total = alpha + underAlpha;
		if (total <= 0) {
			return 0;
		}
		int result = (int) Math.round(total * 255) << 24;
		for (int shift = 0; shift <= 16; shift += 8) {
			result |= (int) Math.round(((color >> shift & 0xFF) * alpha + (under >> shift & 0xFF) * underAlpha) / total) << shift;
		}
		return result;
	}
}
