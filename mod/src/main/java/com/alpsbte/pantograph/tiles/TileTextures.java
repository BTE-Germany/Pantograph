package com.alpsbte.pantograph.tiles;

import com.alpsbte.pantograph.Pantograph;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;

/**
 * Tile textures on the GPU, render thread only. Missing tiles are requested from the
 * {@link TileDownloader}; decoded images arrive through a queue and are uploaded a few per frame.
 * The least recently drawn tiles are freed once more than {@code maxLoaded} are loaded.
 */
public final class TileTextures implements AutoCloseable {

	/** Uploads per frame, so a burst of cached tiles doesn't stall a frame. */
	private static final int UPLOADS_PER_FRAME = 12;
	/** Wait before asking again for a tile that failed with a retryable error. */
	private static final long RETRY_NANOS = 15_000_000_000L;
	/** How long a tile takes to fade in. */
	private static final long FADE_NANOS = 160_000_000L;
	/** A tile not drawn for this long has left the screen; less may just be a slow frame. */
	private static final long GONE_NANOS = 250_000_000L;
	private static final AtomicLong TEXTURE_IDS = new AtomicLong();

	/** What is known about a tile. */
	public enum State {
		/** Not requested (or forgotten again). */
		UNKNOWN,
		LOADING,
		LOADED,
		/** The server has no such tile, or it failed to load. */
		MISSING
	}

	private static final class Slot {
		State state = State.LOADING;
		/** The texture's name in the game's texture manager, or null while there is none. */
		Identifier texture;
		boolean transparent;
		/** When it was last drawn in its own place, and since when it fades in; only if {@code shown} before. */
		boolean shown;
		long shownAt;
		long fadesSince;
		/** Why it is missing, if it is. */
		TileDownloader.Failure failure;
		long lastFrame;
		long retryAt;
	}

	private final TileDownloader downloader;
	private final int maxLoaded;
	private final Map<TileKey, Slot> slots = new LinkedHashMap<>(256, 0.75f, true);
	private final ConcurrentLinkedQueue<TileDownloader.Delivery> inbox = new ConcurrentLinkedQueue<>();
	private long frame = 0;
	private long now = System.nanoTime();
	/** The zoom level on screen, and since when. */
	private int level = -1;
	private long levelSince;
	private int loaded = 0;

	public TileTextures(TileSource source, TileDiskCache cache, int connections, String userAgent, int maxLoaded) {
		this.maxLoaded = maxLoaded;
		this.downloader = new TileDownloader(source, cache, connections, userAgent, this.inbox::add);
	}

	public TileSource source() {
		return this.downloader.source();
	}

	/**
	 * Call once per frame before drawing: uploads arrived tiles and frees old ones.
	 *
	 * @param level the zoom level of the tiles about to be drawn
	 */
	public void beginFrame(int level) {
		this.frame++;
		this.now = System.nanoTime();
		if (level != this.level) {
			this.level = level;
			this.levelSince = this.now;
		}
		int uploads = 0;
		TileDownloader.Delivery delivery;
		while (uploads < UPLOADS_PER_FRAME && (delivery = this.inbox.poll()) != null) {
			if (this.accept(delivery)) {
				uploads++;
			}
		}
		this.evict();
	}

	/**
	 * The texture of a tile, or null while it isn't loaded. Requests the tile if needed, so call it
	 * only for tiles that are on screen.
	 */
	public Identifier get(TileKey key) {
		Slot slot = this.slots.get(key);
		if (slot == null) {
			slot = new Slot();
			this.slots.put(key, slot);
			this.downloader.load(key);
		} else if (slot.state == State.LOADING) {
			this.downloader.touch(key);
		} else if (slot.state == State.MISSING && slot.retryAt != 0 && this.now - slot.retryAt > 0) {
			slot.state = State.LOADING;
			slot.retryAt = 0;
			this.downloader.load(key);
		}
		slot.lastFrame = this.frame;
		return slot.state == State.LOADED ? slot.texture : null;
	}

	/** The texture of a tile if it is already loaded, without requesting it. */
	public Identifier peek(TileKey key) {
		Slot slot = this.slots.get(key);
		if (slot == null || slot.state != State.LOADED) {
			return null;
		}
		slot.lastFrame = this.frame;
		return slot.texture;
	}

	/**
	 * How far a loaded tile that is drawn in its own place has faded in, 0 to 1; call once per frame for it. Tiles fade in
	 * when they have just loaded, and when the map changes to their zoom level. Moving the map just uncovers them.
	 */
	public float fadeIn(TileKey key) {
		Slot slot = this.slots.get(key);
		if (slot == null || slot.state != State.LOADED) {
			return 0;
		}
		if (!slot.shown || this.now - slot.shownAt > GONE_NANOS) {
			boolean fades = !slot.shown || this.now - this.levelSince < FADE_NANOS;
			slot.fadesSince = fades ? this.now : this.now - FADE_NANOS;
			slot.shown = true;
		}
		slot.shownAt = this.now;
		return Math.clamp((float) (this.now - slot.fadesSince) / FADE_NANOS, 0f, 1f);
	}

	/** The state of a tile, without requesting it. */
	public State state(TileKey key) {
		Slot slot = this.slots.get(key);
		return slot == null ? State.UNKNOWN : slot.state;
	}

	/** Whether a loaded tile has transparent (no data) pixels. */
	public boolean isTransparent(TileKey key) {
		Slot slot = this.slots.get(key);
		return slot != null && slot.state == State.LOADED && slot.transparent;
	}

	/**
	 * Whether the server has no such tile (unlike one that failed to load, or a blank tile that marks
	 * "no map here"). Often the server just doesn't go this deep here, and a tile further up has the area.
	 */
	public boolean isNotFound(TileKey key) {
		Slot slot = this.slots.get(key);
		return slot != null && slot.state == State.MISSING && slot.failure == TileDownloader.Failure.NOT_FOUND;
	}

	public int loadedCount() {
		return this.loaded;
	}

	public int queuedDownloads() {
		return this.downloader.queuedDownloads();
	}

	public int downloads() {
		return this.downloader.downloads();
	}

	public int cacheHits() {
		return this.downloader.cacheHits();
	}

	/** Frees every texture and stops the downloader. */
	@Override
	public void close() {
		this.downloader.close();
		for (Slot slot : this.slots.values()) {
			free(slot);
		}
		this.slots.clear();
		this.loaded = 0;
		TileDownloader.Delivery delivery;
		while ((delivery = this.inbox.poll()) != null) {
			if (delivery instanceof TileDownloader.Delivery.Image image) {
				image.image().close();
			}
		}
	}

	/** @return whether a texture was uploaded */
	private boolean accept(TileDownloader.Delivery delivery) {
		Slot slot = this.slots.get(delivery.key());
		switch (delivery) {
			case TileDownloader.Delivery.Image image -> {
				if (slot == null) {
					// Evicted while loading.
					image.image().close();
					return false;
				}
				TileTexture texture;
				try {
					texture = new TileTexture(image.key(), image.image());
				} catch (RuntimeException e) {
					image.image().close();
					Pantograph.LOGGER.warn("Could not upload tile {}", image.key(), e);
					slot.state = State.MISSING;
					slot.failure = TileDownloader.Failure.UNUSABLE;
					return false;
				}
				if (slot.texture != null) {
					// A revalidated tile replaces the stale one.
					free(slot);
				} else {
					this.loaded++;
				}
				slot.texture = Identifier.fromNamespaceAndPath(Pantograph.MOD_ID, "tile/" + TEXTURE_IDS.incrementAndGet());
				Minecraft.getInstance().getTextureManager().register(slot.texture, texture);
				slot.transparent = image.transparent();
				slot.state = State.LOADED;
				return true;
			}
			case TileDownloader.Delivery.Failed failed -> {
				if (slot != null && slot.state == State.LOADING) {
					slot.state = State.MISSING;
					slot.failure = failed.failure();
					slot.retryAt = failed.failure() == TileDownloader.Failure.TEMPORARY ? System.nanoTime() + RETRY_NANOS : 0;
				}
				return false;
			}
			case TileDownloader.Delivery.Dropped dropped -> {
				if (slot != null && slot.state == State.LOADING) {
					// Requested again from scratch if it comes back on screen.
					this.slots.remove(dropped.key());
				}
				return false;
			}
		}
	}

	/** Frees the least recently drawn tiles beyond {@code maxLoaded}; never ones drawn this frame. */
	private void evict() {
		if (this.slots.size() <= this.maxLoaded) {
			return;
		}
		Iterator<Map.Entry<TileKey, Slot>> it = this.slots.entrySet().iterator();
		while (this.slots.size() > this.maxLoaded && it.hasNext()) {
			Slot slot = it.next().getValue();
			if (slot.lastFrame >= this.frame - 1) {
				// Access order: everything after this was used at least as recently.
				break;
			}
			if (slot.texture != null) {
				free(slot);
				this.loaded--;
			}
			it.remove();
		}
	}

	private static void free(Slot slot) {
		if (slot.texture != null) {
			Minecraft.getInstance().getTextureManager().release(slot.texture);
			slot.texture = null;
		}
	}

	/** Smooth at every size, and without the opposite edge bleeding in. */
	private static final class TileTexture extends DynamicTexture {

		TileTexture(TileKey key, NativeImage image) {
			super(() -> "pantograph tile " + key, image);
			this.sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
		}
	}
}
