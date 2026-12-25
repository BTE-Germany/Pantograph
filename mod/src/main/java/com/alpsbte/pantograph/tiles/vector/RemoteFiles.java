package com.alpsbte.pantograph.tiles.vector;

import com.alpsbte.pantograph.Pantograph;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/**
 * Files from the web, kept on disk: a style, its vector tiles, fonts and icons. Blocks the calling thread; thread-safe.
 * Backs off from a server that fails.
 */
final class RemoteFiles {

	private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(20);
	private static final long MAX_BACKOFF_MILLIS = 60_000;
	private static final int MAX_SIZE = 32 * 1024 * 1024;

	private static final class Backoff {
		int failures;
		long untilMillis;
	}

	private final Path folder;
	private final HttpClient http;
	private final String userAgent;
	/** Per host; guarded by itself. */
	private final Map<String, Backoff> backoffs = new HashMap<>();

	RemoteFiles(Path folder, HttpClient http, String userAgent) {
		this.folder = folder;
		this.http = http;
		this.userAgent = userAgent;
	}

	/**
	 * @param ttl how old the file on disk may be; an older one is still used while the server can't be reached
	 * @return the file, or null if the server doesn't have it
	 * @throws IOException if it can't be had for now
	 */
	byte[] get(String url, Duration ttl) throws IOException, InterruptedException {
		Path file = this.folder.resolve(nameOf(url));
		byte[] kept = null;
		if (Files.isRegularFile(file)) {
			kept = Files.readAllBytes(file);
			if (System.currentTimeMillis() - Files.getLastModifiedTime(file).toMillis() < ttl.toMillis()) {
				return orNull(kept);
			}
		}
		byte[] data;
		try {
			data = this.download(url);
		} catch (IOException e) {
			if (kept != null) {
				return orNull(kept);
			}
			throw e;
		}
		this.keep(file, data == null ? new byte[0] : data);
		return data;
	}

	/** An empty file marks one the server doesn't have. */
	private static byte[] orNull(byte[] kept) {
		return kept.length == 0 ? null : kept;
	}

	private void keep(Path file, byte[] data) {
		try {
			Files.createDirectories(this.folder);
			Path part = Files.createTempFile(this.folder, "part", null);
			Files.write(part, data);
			Files.move(part, file, StandardCopyOption.REPLACE_EXISTING);
		} catch (IOException e) {
			Pantograph.LOGGER.debug("Could not keep {}", file, e);
		}
	}

	private byte[] download(String url) throws IOException, InterruptedException {
		URI uri;
		HttpRequest request;
		try {
			uri = URI.create(url);
			request = HttpRequest.newBuilder(uri).timeout(REQUEST_TIMEOUT).header("User-Agent", this.userAgent)
					.header("Accept-Encoding", "gzip").GET().build();
		} catch (IllegalArgumentException e) {
			throw new IOException("Not a usable URL: " + url, e);
		}
		synchronized (this.backoffs) {
			Backoff backoff = this.backoffs.get(uri.getHost());
			if (backoff != null && System.currentTimeMillis() < backoff.untilMillis) {
				throw new IOException("Backing off from " + uri.getHost());
			}
		}
		HttpResponse<byte[]> response;
		try {
			response = this.http.send(request, HttpResponse.BodyHandlers.ofByteArray());
		} catch (IOException e) {
			this.backOff(uri.getHost());
			throw e;
		}
		int status = response.statusCode();
		if (status == 429 || status >= 500) {
			Pantograph.LOGGER.warn("{} answered {}, backing off", uri.getHost(), status);
			this.backOff(uri.getHost());
			throw new IOException("Status " + status);
		}
		synchronized (this.backoffs) {
			this.backoffs.remove(uri.getHost());
		}
		return status == 200 && response.body().length > 0 ? unzipped(response.body()) : null;
	}

	private void backOff(String host) {
		synchronized (this.backoffs) {
			Backoff backoff = this.backoffs.computeIfAbsent(host, any -> new Backoff());
			backoff.failures++;
			backoff.untilMillis = System.currentTimeMillis() + Math.min(MAX_BACKOFF_MILLIS, 500L << Math.min(backoff.failures, 10));
		}
	}

	/** Tile servers also send tiles zipped without saying so. */
	private static byte[] unzipped(byte[] data) throws IOException {
		if (data.length < 2 || (data[0] & 0xFF) != 0x1F || (data[1] & 0xFF) != 0x8B) {
			return data;
		}
		try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(data))) {
			byte[] plain = in.readNBytes(MAX_SIZE + 1);
			if (plain.length > MAX_SIZE) {
				throw new IOException("File too large");
			}
			return plain;
		}
	}

	private static String nameOf(String url) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(url.getBytes(StandardCharsets.UTF_8)), 0, 16);
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}
}
