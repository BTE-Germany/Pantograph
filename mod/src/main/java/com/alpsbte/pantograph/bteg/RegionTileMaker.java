package com.alpsbte.pantograph.bteg;

import com.alpsbte.pantograph.tiles.TileKey;
import com.alpsbte.pantograph.tiles.TileMaker;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import javax.imageio.ImageIO;

/** Draws the regions on see-through tiles, to lie over the map's. */
final class RegionTileMaker implements TileMaker {

	static final int SIZE = 384;
	/** Around a tile, in tiles: lines reach across its border. */
	static final double MARGIN = 0.02;
	private static final int FILL_ALPHA = 0x48;
	private static final Color EDGE = new Color(0x10, 0x10, 0x10, 0x90);
	private static final BasicStroke LINE = new BasicStroke(2.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);
	private static final BasicStroke EDGE_LINE = new BasicStroke(5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);
	/** Smaller regions are drawn as a square of this size. */
	private static final double MIN_SIDE = 5;

	private final Supplier<List<Region>> regions;
	private final BooleanSupplier fill;

	RegionTileMaker(Supplier<List<Region>> regions, BooleanSupplier fill) {
		this.regions = regions;
		this.fill = fill;
	}

	@Override
	public Duration ttl() {
		return Duration.ZERO;
	}

	/** Never "complete", so it isn't kept on disk: regions change, and drawing them is quicker than reading. */
	@Override
	public Result make(TileKey key) {
		BufferedImage image = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_ARGB);
		Graphics2D graphics = image.createGraphics();
		graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
		graphics.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
		double world = (double) SIZE * TileKey.tilesPerSide(key.z());
		for (Region region : this.regions.get()) {
			if (!region.near(key, MARGIN)) {
				continue;
			}
			double left = key.x() * (double) SIZE;
			double top = key.y() * (double) SIZE;
			Color color = new Color(region.rgb());
			double[] bounds = region.bounds();
			double width = (bounds[2] - bounds[0]) * world;
			double height = (bounds[3] - bounds[1]) * world;
			if (width < MIN_SIDE && height < MIN_SIDE) {
				double x = (bounds[0] + bounds[2]) / 2 * world - left - MIN_SIDE / 2;
				double y = (bounds[1] + bounds[3]) / 2 * world - top - MIN_SIDE / 2;
				graphics.setColor(EDGE);
				graphics.fill(new java.awt.geom.Rectangle2D.Double(x - 1, y - 1, MIN_SIDE + 2, MIN_SIDE + 2));
				graphics.setColor(color);
				graphics.fill(new java.awt.geom.Rectangle2D.Double(x, y, MIN_SIDE, MIN_SIDE));
				continue;
			}
			Path2D path = new Path2D.Double(Path2D.WIND_EVEN_ODD);
			double[] outline = region.outline();
			for (int i = 0; i < outline.length; i += 2) {
				double x = outline[i] * world - left;
				double y = outline[i + 1] * world - top;
				if (i == 0) {
					path.moveTo(x, y);
				} else {
					path.lineTo(x, y);
				}
			}
			path.closePath();
			if (this.fill.getAsBoolean()) {
				graphics.setColor(new Color(color.getRed(), color.getGreen(), color.getBlue(), FILL_ALPHA));
				graphics.fill(path);
			}
			// Dark edges, so the line shows on maps and imagery.
			graphics.setColor(EDGE);
			graphics.setStroke(EDGE_LINE);
			graphics.draw(path);
			graphics.setColor(color);
			graphics.setStroke(LINE);
			graphics.draw(path);
		}
		graphics.dispose();
		ByteArrayOutputStream png = new ByteArrayOutputStream();
		try {
			ImageIO.write(image, "png", png);
		} catch (IOException e) {
			throw new IllegalStateException(e); // to memory
		}
		return new Result(png.toByteArray(), false, null);
	}
}
