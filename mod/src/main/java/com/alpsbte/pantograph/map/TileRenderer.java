package com.alpsbte.pantograph.map;

import com.alpsbte.pantograph.Pantograph;
import com.alpsbte.pantograph.tiles.Credit;
import com.alpsbte.pantograph.tiles.MapLayer;
import com.alpsbte.pantograph.tiles.TileKey;
import com.alpsbte.pantograph.tiles.TileTextures;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import org.joml.Matrix3x2fStack;

/**
 * Draws map tiles for a {@link MapView}, one map pixel per screen pixel. Used by the map screen and
 * the minimap. Render thread only.
 */
public final class TileRenderer {

	/** Tile levels to go up looking for a lower-resolution stand-in for a missing tile. */
	private static final int MAX_FALLBACK_LEVELS = 6;
	/** Tile levels to go down looking for the smaller tiles just on screen while zooming out. */
	private static final int MAX_DEEPER_LEVELS = 3;

	private TileRenderer() {}

	/**
	 * Draws the visible tiles of a layer. Where the layer has no imagery (outside its bounds, a
	 * missing tile, or transparent "no data" pixels) its fallback layer is drawn underneath. Fallback
	 * tiles are only requested there, not while the layer's own tile is still loading.
	 *
	 * <p>Where the server has no tile this deep (it answered "not found"), the layer's nearest tile
	 * further up stands in, scaled up, as past the source's max zoom: national orthophotos often have
	 * their deepest zoom only in some cities. Outside the imagery that tile is "no data" too, so the
	 * fallback layer still shows there.
	 *
	 * <p>While a tile loads, what is there of the levels above and below shows in its place, and the tile then fades in
	 * over it: zooming never leaves holes, and changes from one level to the next without a jump.
	 *
	 * @param ratio   screen pixels per GUI unit (the view works in screen pixels)
	 * @param originX GUI position of the view's top left corner
	 * @return whom to credit for the imagery actually on screen
	 */
	public static Shown drawLayer(GuiGraphicsExtractor graphics, double ratio, MapView view, float originX, float originY,
			MapLayer layer, MapLayer fallback) {
		TileTextures tiles = Pantograph.tiles(layer);
		TileTextures fallbackTiles = fallback == null ? null : Pantograph.tiles(fallback);
		MapView.TileLayout layout = view.layout(view.tileZoom(layer.source().maxZoom()));
		tiles.beginFrame(layout.tileZoom());
		if (fallbackTiles != null) {
			fallbackTiles.beginFrame(layout.tileZoom());
		}
		Set<Credit> credits = new LinkedHashSet<>();
		Set<Credit> fallbackCredits = new LinkedHashSet<>();
		int perSide = layout.tilesPerSide();

		for (int row = 0; row < layout.rows(); row++) {
			int tileY = layout.firstY() + row;
			if (tileY < 0 || tileY >= perSide) {
				continue;
			}
			for (int col = 0; col < layout.columns(); col++) {
				TileKey key = new TileKey(layout.tileZoom(), Math.floorMod(layout.firstX() + col, perSide), tileY);
				double x = layout.originX() + col * layout.tileSize();
				double y = layout.originY() + row * layout.tileSize();

				boolean covered = layer.covers(key);
				Identifier own = covered ? tiles.get(key) : null;
				float shown = own == null ? 0 : tiles.fadeIn(key);
				TileKey standIn = covered && own == null && tiles.isNotFound(key) ? standInFor(tiles, key) : null;
				if (fallbackTiles != null) {
					TileTextures.State state = covered ? tiles.state(key) : TileTextures.State.MISSING;
					boolean needed = standIn != null ? tiles.isTransparent(standIn)
							: state == TileTextures.State.MISSING || tiles.isTransparent(key);
					// While the layer's tile loads or fades in, show the fallback only if it is already there.
					if (needed || state == TileTextures.State.LOADING || own != null && shown < 1) {
						drawTile(graphics, ratio, originX, originY, fallbackTiles, fallback, key, needed, x, y, layout.tileSize(), 1, fallbackCredits);
					}
				}
				if (own != null) {
					if (shown < 1) {
						// What stood in for it goes as the tile comes; under an opaque one it can just stay.
						drawStandIns(graphics, ratio, originX, originY, tiles, layer, key, x, y, layout.tileSize(),
								tiles.isTransparent(key) ? 1 - shown : 1, credits);
					}
					blitPart(graphics, ratio, originX, originY, own, key, key, x, y, layout.tileSize(), shown);
					credits.addAll(layer.source().credits(key));
				} else if (standIn != null) {
					blitPart(graphics, ratio, originX, originY, tiles.peek(standIn), key, standIn, x, y, layout.tileSize(), 1);
					credits.addAll(layer.source().credits(standIn));
				} else if (covered && tiles.state(key) == TileTextures.State.LOADING) {
					// Not for a missing tile, unless the server has none this deep (above): elsewhere the fallback
					// layer belongs.
					drawStandIns(graphics, ratio, originX, originY, tiles, layer, key, x, y, layout.tileSize(), 1, credits);
				}
			}
		}
		// The selected layer's while nothing is loaded yet.
		if (credits.isEmpty() && fallbackCredits.isEmpty() && !layer.source().attribution().isBlank()) {
			credits.add(new Credit(layer.source().attribution(), layer.source().shortAttribution()));
		}
		credits.addAll(fallbackCredits);
		return new Shown(List.copyOf(credits));
	}

	/** What is on screen: whom to credit for it, the selected layer's sources first. */
	public record Shown(List<Credit> credits) {

		/** The credits to show, each once. */
		public List<String> credits(boolean shortForm) {
			return this.credits.stream().map(shortForm ? Credit::brief : Credit::full).filter(credit -> !credit.isBlank()).distinct().toList();
		}
	}

	/** Draws what is loaded for the area of a tile that isn't there yet: the tile above, and on it the smaller ones below. */
	private static void drawStandIns(GuiGraphicsExtractor graphics, double ratio, float originX, float originY, TileTextures tiles, MapLayer layer,
			TileKey key, double x, double y, double size, float opacity, Set<Credit> credits) {
		List<TileKey> deeper = new ArrayList<>();
		boolean complete = collectDeeper(tiles, key, Math.min(MAX_DEEPER_LEVELS, layer.source().maxZoom() - key.z()), deeper);
		if (!complete) {
			drawTile(graphics, ratio, originX, originY, tiles, layer, key, false, x, y, size, opacity, credits);
		}
		for (TileKey part : deeper) {
			// See-through ones over the tile above would show everything twice.
			if (complete || !tiles.isTransparent(part)) {
				int levels = part.z() - key.z();
				double partSize = size / (1 << levels);
				blitPart(graphics, ratio, originX, originY, tiles.peek(part), part, part, x + (part.x() - (key.x() << levels)) * partSize,
						y + (part.y() - (key.y() << levels)) * partSize, partSize, opacity);
				credits.addAll(layer.source().credits(part));
			}
		}
	}

	/** Finds the largest loaded tiles within {@code key}, up to {@code levels} below it. @return whether they cover it */
	private static boolean collectDeeper(TileTextures tiles, TileKey key, int levels, List<TileKey> found) {
		if (levels <= 0) {
			return false;
		}
		boolean complete = true;
		for (int i = 0; i < 4; i++) {
			TileKey part = new TileKey(key.z() + 1, key.x() * 2 + i % 2, key.y() * 2 + i / 2);
			if (tiles.state(part) == TileTextures.State.LOADED) {
				found.add(part);
			} else {
				complete &= collectDeeper(tiles, part, levels - 1, found);
			}
		}
		return complete;
	}

	/**
	 * Draws the area of {@code key} from a layer: its tile (requested if {@code request}), else the
	 * matching part of a loaded tile further up. Deeper than the layer goes, the matching part of its
	 * deepest tile is used.
	 *
	 * @param credits gets whom to credit for what was drawn
	 */
	private static void drawTile(GuiGraphicsExtractor graphics, double ratio, float originX, float originY, TileTextures tiles, MapLayer layer, TileKey key,
			boolean request, double x, double y, double size, float opacity, Set<Credit> credits) {
		int maxZoom = layer.source().maxZoom();
		int first = Math.max(0, key.z() - maxZoom);
		for (int levels = first; levels <= Math.min(key.z(), first + MAX_FALLBACK_LEVELS); levels++) {
			TileKey source = key.ancestor(levels);
			boolean deepest = levels == first;
			Identifier texture = request && deepest && layer.covers(source) ? tiles.get(source) : tiles.peek(source);
			if (texture != null) {
				blitPart(graphics, ratio, originX, originY, texture, key, source, x, y, size, opacity);
				credits.addAll(layer.source().credits(source));
				return;
			}
		}
	}

	/**
	 * The nearest loaded tile above one the server doesn't have, past others it doesn't have either;
	 * requests the next one up if it isn't known yet. Null while there is none (yet), or a tile on the
	 * way failed otherwise (a blank one marks "no map here": the fallback layer belongs there).
	 */
	private static TileKey standInFor(TileTextures tiles, TileKey key) {
		for (int levels = 1; levels <= Math.min(key.z(), MAX_FALLBACK_LEVELS); levels++) {
			TileKey up = key.ancestor(levels);
			if (tiles.get(up) != null) {
				return up;
			}
			if (!tiles.isNotFound(up)) {
				return null;
			}
		}
		return null;
	}

	/**
	 * Draws the part of {@code source}'s texture (the tile itself or one further up) that covers {@code key} into the
	 * square at {@code x}, {@code y} (view pixels).
	 */
	private static void blitPart(GuiGraphicsExtractor graphics, double ratio, float originX, float originY, Identifier texture,
			TileKey key, TileKey source, double x, double y, double size, float opacity) {
		int alpha = Math.round(opacity * 255);
		if (alpha == 0) {
			return;
		}
		int levels = key.z() - source.z();
		// The texture measured in tiles of the key's level.
		int across = 1 << levels;
		Matrix3x2fStack pose = graphics.pose();
		pose.pushMatrix();
		pose.translate(originX + (float) (x / ratio), originY + (float) (y / ratio));
		pose.scale((float) (size / ratio / MapView.TILE_SIZE));
		graphics.blit(RenderPipelines.GUI_TEXTURED, texture, 0, 0, key.x() - (source.x() << levels), key.y() - (source.y() << levels),
				MapView.TILE_SIZE, MapView.TILE_SIZE, 1, 1, across, across, alpha << 24 | 0xFFFFFF);
		pose.popMatrix();
	}
}
