package com.alpsbte.pantograph.bteg;

import com.alpsbte.pantograph.projection.GeoPos;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.zip.GZIPInputStream;

/**
 * What BTE Germany's map offers the mod under {@code /api/mod} (docs/PANTOGRAPH_MOD.md in its repository). Answers come on
 * a background thread; failures are {@link Failure}s.
 */
final class MapApi {

	private static final Duration TIMEOUT = Duration.ofSeconds(20);
	/** Creating a region looks up its address and buildings. */
	private static final Duration SAVE_TIMEOUT = Duration.ofSeconds(60);
	private static final int MAX_SIZE = 64 * 1024 * 1024;

	/** Couldn't be reached, or answered something that makes no sense. */
	static final String UNREACHABLE = "UNREACHABLE";
	/** The website is there, but too old for the mod. */
	static final String UNSUPPORTED = "UNSUPPORTED";

	/** Why a request failed: one of the API's error codes, or of those above. */
	static final class Failure extends RuntimeException {
		private final String code;

		Failure(String code, String message) {
			super(message);
			this.code = code;
		}

		String code() {
			return this.code;
		}

		static Failure of(Throwable error) {
			Throwable cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
			return cause instanceof Failure failure ? failure : new Failure(UNREACHABLE, cause.toString());
		}
	}

	/** @param regions null if they are still the ones with the {@code etag} asked with */
	record Listing(RegionIndex regions, String etag) {}

	/** @param username may be null */
	record Profile(String username, boolean canCreate, boolean canEditAll) {}

	private final String url;
	private final HttpClient http;
	private final String userAgent;

	/** @param url the website, without a slash at the end */
	MapApi(String url, HttpClient http, String userAgent) {
		this.url = url;
		this.http = http;
		this.userAgent = userAgent;
	}

	/** Whether a server may be told secrets: encrypted, or on this computer. */
	static boolean isSafe(URI uri) {
		String host = uri.getHost() == null ? "" : uri.getHost();
		return "https".equalsIgnoreCase(uri.getScheme())
				|| "http".equalsIgnoreCase(uri.getScheme()) && (host.equals("127.0.0.1") || host.equals("localhost") || host.equals("[::1]"));
	}

	CompletableFuture<Listing> regions(String etag) {
		HttpRequest.Builder request = this.request("/regions", null);
		if (etag != null) {
			request.header("If-None-Match", etag);
		}
		return this.send(request.GET()).thenApply(response -> {
			if (response.statusCode() == 304) {
				return new Listing(null, etag);
			}
			List<Region> regions = new ArrayList<>();
			for (JsonElement region : json(response).getAsJsonArray("regions")) {
				regions.add(region(region.getAsJsonObject()));
			}
			return new Listing(new RegionIndex(regions), response.headers().firstValue("ETag").orElse(null));
		}).exceptionally(MapApi::fail);
	}

	/** @param token of the player, or null */
	CompletableFuture<RegionDetails> details(String id, String token) {
		return this.send(this.request("/regions/" + id, token).GET()).thenApply(MapApi::details).exceptionally(MapApi::fail);
	}

	CompletableFuture<Profile> me(String token) {
		return this.send(this.request("/me", token).GET()).thenApply(response -> {
			JsonObject json = json(response);
			return new Profile(string(json, "username"), json.get("canCreate").getAsBoolean(), json.get("canEditAll").getAsBoolean());
		}).exceptionally(MapApi::fail);
	}

	/** @param force create it although someone is building a trial plot there */
	CompletableFuture<RegionDetails> create(List<GeoPos> polygon, boolean force, String token) {
		JsonObject body = new JsonObject();
		body.add("polygon", polygon(polygon));
		body.addProperty("force", force);
		return this.save("POST", "/regions", body, token);
	}

	/** @param changes "polygon", "finished", "description", "force" */
	CompletableFuture<RegionDetails> change(String id, JsonObject changes, String token) {
		return this.save("PATCH", "/regions/" + id, changes, token);
	}

	CompletableFuture<Void> delete(String id, String token) {
		return this.send(this.request("/regions/" + id, token).DELETE()).<Void>thenApply(response -> null).exceptionally(MapApi::fail);
	}

	private CompletableFuture<RegionDetails> save(String method, String path, JsonObject body, String token) {
		HttpRequest.Builder request = this.request(path, token).timeout(SAVE_TIMEOUT).header("Content-Type", "application/json")
				.method(method, HttpRequest.BodyPublishers.ofString(body.toString()));
		return this.send(request).thenApply(MapApi::details).exceptionally(MapApi::fail);
	}

	private HttpRequest.Builder request(String path, String token) {
		URI uri = URI.create(this.url + "/api/mod" + path);
		HttpRequest.Builder request = HttpRequest.newBuilder(uri).timeout(TIMEOUT).header("User-Agent", this.userAgent)
				.header("Accept", "application/json").header("Accept-Encoding", "gzip");
		if (token != null && isSafe(uri)) {
			request.header("Authorization", "Bearer " + token);
		}
		return request;
	}

	private CompletableFuture<HttpResponse<byte[]>> send(HttpRequest.Builder request) {
		return this.http.sendAsync(request.build(), HttpResponse.BodyHandlers.ofByteArray()).thenApply(response -> {
			int status = response.statusCode();
			if (status == 304 || status >= 200 && status < 300) {
				return response;
			}
			String code = null;
			try {
				code = string(json(response), "error");
			} catch (RuntimeException e) {
				// not the API's answer
			}
			throw new Failure(code != null ? code : status == 404 ? UNSUPPORTED : UNREACHABLE, "Status " + status);
		});
	}

	private static <T> T fail(Throwable error) {
		throw Failure.of(error);
	}

	static JsonObject json(HttpResponse<byte[]> response) {
		return JsonParser.parseString(new String(body(response), StandardCharsets.UTF_8)).getAsJsonObject();
	}

	/** Unpacked. */
	static byte[] body(HttpResponse<byte[]> response) {
		byte[] body = response.body();
		if (body.length > 2 && (body[0] & 0xFF) == 0x1F && (body[1] & 0xFF) == 0x8B) {
			try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(body))) {
				body = in.readNBytes(MAX_SIZE);
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			}
		}
		return body;
	}

	private static RegionDetails details(HttpResponse<byte[]> response) {
		JsonObject json = json(response);
		List<String> builders = new ArrayList<>();
		json.getAsJsonArray("builders").forEach(builder -> builders.add(builder.getAsString()));
		return new RegionDetails(region(json), string(json, "state"), string(json, "address"), json.get("area").getAsDouble(),
				json.get("buildings").isJsonNull() ? 0 : json.get("buildings").getAsInt(), string(json, "description"), string(json, "creator"),
				List.copyOf(builders), json.get("canEdit").getAsBoolean(), null, null);
	}

	private static Region region(JsonObject json) {
		List<GeoPos> polygon = new ArrayList<>();
		for (JsonElement point : json.getAsJsonArray("polygon")) {
			polygon.add(new GeoPos(point.getAsJsonArray().get(0).getAsDouble(), point.getAsJsonArray().get(1).getAsDouble()));
		}
		if (polygon.size() > 1 && polygon.getFirst().equals(polygon.getLast())) {
			polygon.removeLast();
		}
		if (polygon.isEmpty()) {
			throw new IllegalArgumentException("A region without a polygon");
		}
		return Region.of(json.get("id").getAsString(), json.get("type").getAsString().toLowerCase(Locale.ROOT), json.get("finished").getAsBoolean(),
				string(json, "city"), polygon);
	}

	static JsonArray polygon(List<GeoPos> points) {
		JsonArray polygon = new JsonArray();
		for (GeoPos point : points) {
			JsonArray pair = new JsonArray();
			pair.add(point.lat());
			pair.add(point.lon());
			polygon.add(pair);
		}
		return polygon;
	}

	/** Null if there is none, or it is blank. */
	static String string(JsonObject json, String name) {
		JsonElement value = json.get(name);
		return value == null || !value.isJsonPrimitive() || value.getAsString().isBlank() ? null : value.getAsString();
	}
}
