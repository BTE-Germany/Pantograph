package com.alpsbte.pantograph.tiles;

import com.alpsbte.pantograph.Pantograph;
import java.awt.AlphaComposite;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import javax.imageio.ImageIO;

/**
 * Downloads the tiles of a {@link TileMosaic} and puts together those that need several services. Blocks the calling
 * thread; thread-safe. Backs off from each service on its own, so one that is down doesn't hold up the others.
 */
final class MosaicFetcher implements TileMaker {

	/** Orthophotos change every other year, and the services don't say how long theirs are good for. */
	private static final Duration TTL = Duration.ofDays(30);

	private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(20);
	private static final long MAX_BACKOFF_MILLIS = 60_000;

	/** What a service answered. */
	private record Answer(byte[] data, TileDownloader.Failure failure) {}

	private static final class Backoff {
		int failures;
		long untilMillis;
	}

	private final TileMosaic mosaic;
	private final HttpClient http;
	private final String userAgent;
	/** Per part id; guarded by itself. */
	private final Map<String, Backoff> backoffs = new HashMap<>();

	MosaicFetcher(TileMosaic mosaic, HttpClient http, String userAgent) {
		this.mosaic = mosaic;
		this.http = http;
		this.userAgent = userAgent;
	}

	@Override
	public Duration ttl() {
		return TTL;
	}

	@Override
	public Result make(TileKey key) throws InterruptedException {
		TileMosaic.Selection selection = this.mosaic.select(key);
		if (selection.whole()) {
			Answer answer = this.request(selection.parts().getFirst(), key, false);
			return new Result(answer.data(), answer.data() != null, answer.failure());
		}
		BufferedImage image = null;
		boolean complete = true;
		TileDownloader.Failure failure = TileDownloader.Failure.UNUSABLE;
		for (TileMosaic.Part part : selection.parts()) {
			Answer answer = this.request(part, key, true);
			BufferedImage own = answer.data() == null ? null : read(answer.data());
			if (own == null) {
				complete = false;
				if (answer.failure() == TileDownloader.Failure.TEMPORARY) {
					failure = answer.failure();
				}
				continue;
			}
			boolean padded = part.whitePads() && clearWhite(own);
			boolean first = image == null;
			if (first) {
				image = new BufferedImage(TileSource.TILE_SIZE, TileSource.TILE_SIZE, BufferedImage.TYPE_INT_ARGB);
			}
			// Under what is there already: only where that is see-through.
			Graphics2D graphics = image.createGraphics();
			graphics.setComposite(AlphaComposite.DstOver);
			graphics.drawImage(own, 0, 0, TileSource.TILE_SIZE, TileSource.TILE_SIZE, null);
			graphics.dispose();
			BufferedImage soFar = image;
			if (!TileDownloader.hasTransparency(TileSource.TILE_SIZE, TileSource.TILE_SIZE, soFar::getRGB)) {
				if (first && !padded) {
					return new Result(answer.data(), true, null);
				}
				complete = true; // whatever is missing would be hidden
				break;
			}
		}
		if (image == null) {
			return new Result(null, false, failure);
		}
		ByteArrayOutputStream png = new ByteArrayOutputStream();
		try {
			ImageIO.write(image, "png", png);
		} catch (IOException e) {
			throw new IllegalStateException(e); // to memory
		}
		return new Result(png.toByteArray(), complete, null);
	}

	private Answer request(TileMosaic.Part part, TileKey key, boolean transparent) throws InterruptedException {
		if (this.paused(part)) {
			return new Answer(null, TileDownloader.Failure.TEMPORARY);
		}
		HttpRequest request = HttpRequest.newBuilder(part.uri(key, transparent))
				.timeout(REQUEST_TIMEOUT)
				.header("User-Agent", this.userAgent)
				.GET().build();
		HttpResponse<byte[]> response;
		try {
			response = this.http.send(request, HttpResponse.BodyHandlers.ofByteArray());
		} catch (IOException e) {
			Pantograph.LOGGER.debug("Tile {} of {} failed: {}", key, part.id(), e.toString());
			this.backOff(part);
			return new Answer(null, TileDownloader.Failure.TEMPORARY);
		}
		int status = response.statusCode();
		if (status == 429 || status >= 500) {
			Pantograph.LOGGER.warn("The map service of {} answered {} for {}, backing off", part.id(), status, key);
			this.backOff(part);
			return new Answer(null, TileDownloader.Failure.TEMPORARY);
		}
		synchronized (this.backoffs) {
			this.backoffs.remove(part.id());
		}
		// These services report errors as XML, often with status 200.
		if (status != 200 || TileFetcher.contentType(response.body()) == null) {
			Pantograph.LOGGER.debug("The map service of {} has no image for {} ({})", part.id(), key, status);
			return new Answer(null, TileDownloader.Failure.UNUSABLE);
		}
		return new Answer(response.body(), null);
	}

	private boolean paused(TileMosaic.Part part) {
		synchronized (this.backoffs) {
			Backoff backoff = this.backoffs.get(part.id());
			return backoff != null && System.currentTimeMillis() < backoff.untilMillis;
		}
	}

	private void backOff(TileMosaic.Part part) {
		synchronized (this.backoffs) {
			Backoff backoff = this.backoffs.computeIfAbsent(part.id(), id -> new Backoff());
			backoff.failures++;
			backoff.untilMillis = System.currentTimeMillis() + Math.min(MAX_BACKOFF_MILLIS, 500L << Math.min(backoff.failures, 10));
		}
	}

	/** Makes pure white see-through. @return whether there was any */
	private static boolean clearWhite(BufferedImage image) {
		boolean any = false;
		for (int y = 0; y < image.getHeight(); y++) {
			for (int x = 0; x < image.getWidth(); x++) {
				if (image.getRGB(x, y) == 0xFFFFFFFF) {
					image.setRGB(x, y, 0);
					any = true;
				}
			}
		}
		return any;
	}

	/** As ARGB, whatever the file has. */
	private static BufferedImage read(byte[] data) {
		try {
			BufferedImage image = ImageIO.read(new ByteArrayInputStream(data));
			if (image == null || image.getType() == BufferedImage.TYPE_INT_ARGB) {
				return image;
			}
			BufferedImage argb = new BufferedImage(image.getWidth(), image.getHeight(), BufferedImage.TYPE_INT_ARGB);
			Graphics2D graphics = argb.createGraphics();
			graphics.drawImage(image, 0, 0, null);
			graphics.dispose();
			return argb;
		} catch (IOException | RuntimeException e) {
			return null;
		}
	}
}
