package com.alpsbte.pantograph.tiles;

import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Duration;

/**
 * Makes the tiles of a source that no server has ready: put together from several services, or drawn from vector data.
 * Blocks the calling thread; thread-safe.
 */
public interface TileMaker {

	/** Creates the maker when its tiles are first needed. */
	@FunctionalInterface
	interface Factory {
		/** @param cache where the source's tiles are kept */
		TileMaker create(Path cache, HttpClient http, String userAgent);
	}

	/**
	 * A tile.
	 *
	 * @param data     PNG or JPEG; null if there is none
	 * @param complete whether everything needed was there; if not, the tile is worth showing but not keeping
	 * @param failure  why there is none
	 */
	record Result(byte[] data, boolean complete, TileDownloader.Failure failure) {}

	Result make(TileKey key) throws InterruptedException;

	/** How long a tile is good for. */
	Duration ttl();
}
