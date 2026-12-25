package com.alpsbte.pantograph.bteg;

import com.alpsbte.pantograph.projection.GeoPos;
import com.alpsbte.pantograph.tiles.GermanBorders;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.stream.JsonReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * The regions of the other build teams, from buildtheearth.net (its code: github.com/BuildTheEarth/web, apps/api). It calls
 * them claims, or progress areas. Those in Germany are left out: BTE Germany's map has them. Answers come on a background
 * thread; failures are {@link MapApi.Failure}s.
 */
final class WorldApi {

	private static final Duration TIMEOUT = Duration.ofSeconds(60);
	/** Saving one counts its buildings and looks up its address, with several tries. */
	private static final Duration SAVE_TIMEOUT = Duration.ofSeconds(180);
	/** What spans more of the world is one across the 180th meridian, or broken. */
	private static final double MAX_WIDTH = 0.25;

	static final String UNREACHABLE = "WORLD_UNREACHABLE";
	/** It didn't accept the player's token. */
	static final String LOGIN_EXPIRED = "WORLD_LOGIN_EXPIRED";
	/** The build team doesn't let the player create regions. */
	static final String TEAM_REFUSED = "WORLD_TEAM_REFUSED";
	/** It couldn't save the region, most likely because the service it counts buildings with is busy. */
	static final String BUSY = "WORLD_BUSY";

	record Team(String id, String name) {}

	/** @param teams those the player may create regions for */
	record Player(String id, List<Team> teams) {}

	private final String url;
	private final HttpClient http;
	private final String userAgent;

	/** @param url with the version, without a slash at the end */
	WorldApi(String url, HttpClient http, String userAgent) {
		this.url = url;
		this.http = http;
		this.userAgent = userAgent;
	}

	/** The regions outside of Germany. */
	CompletableFuture<MapApi.Listing> regions(String etag) {
		HttpRequest.Builder request = this.request("/claims/geojson?active=true", null);
		if (etag != null) {
			request.header("If-None-Match", etag);
		}
		return this.send(request.GET()).thenApply(response -> {
			if (response.statusCode() == 304) {
				return new MapApi.Listing(null, etag);
			}
			return new MapApi.Listing(new RegionIndex(read(MapApi.body(response))), response.headers().firstValue("ETag").orElse(null));
		}).exceptionally(WorldApi::fail);
	}

	/** Reads them one by one, as all together take a lot of memory. Leaves out those that make no sense. */
	static List<Region> read(byte[] geoJson) {
		List<Region> regions = new ArrayList<>();
		try (JsonReader in = new JsonReader(new InputStreamReader(new ByteArrayInputStream(geoJson), StandardCharsets.UTF_8))) {
			in.beginObject();
			while (in.hasNext()) {
				if (!in.nextName().equals("features")) {
					in.skipValue();
					continue;
				}
				in.beginArray();
				while (in.hasNext()) {
					Region region = region(JsonParser.parseReader(in));
					if (region != null) {
						regions.add(region);
					}
				}
				in.endArray();
			}
			in.endObject();
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		return regions;
	}

	/** Null if it is in Germany or has no proper outline. */
	private static Region region(JsonElement feature) {
		try {
			JsonObject json = feature.getAsJsonObject();
			JsonObject geometry = json.getAsJsonObject("geometry");
			if (!geometry.get("type").getAsString().equals("Polygon")) {
				return null;
			}
			List<GeoPos> polygon = new ArrayList<>();
			for (JsonElement point : geometry.getAsJsonArray("coordinates").get(0).getAsJsonArray()) {
				polygon.add(new GeoPos(point.getAsJsonArray().get(1).getAsDouble(), point.getAsJsonArray().get(0).getAsDouble()));
			}
			JsonObject properties = json.getAsJsonObject("properties");
			Region region = region(properties.get("id").getAsString(), properties.get("finished").getAsBoolean(), null, polygon);
			return abroad(region.spot()) ? region : null;
		} catch (RuntimeException e) {
			return null;
		}
	}

	private static Region region(String id, boolean finished, String name, List<GeoPos> polygon) {
		if (polygon.size() > 1 && polygon.getFirst().equals(polygon.getLast())) {
			polygon.removeLast();
		}
		if (polygon.size() < 3 || !polygon.stream().allMatch(pos -> Math.abs(pos.lat()) <= 90 && Math.abs(pos.lon()) <= 180)) {
			throw new IllegalArgumentException("Not an outline");
		}
		Region region = Region.ofWorld(id, finished, name, polygon);
		if (region.bounds()[2] - region.bounds()[0] > MAX_WIDTH) {
			throw new IllegalArgumentException("Too wide");
		}
		return region;
	}

	/** Whether regions there belong to buildtheearth.net and not to BTE Germany's map. */
	static boolean abroad(GeoPos pos) {
		return !GermanBorders.contain(pos.lat(), pos.lon());
	}

	CompletableFuture<RegionDetails> details(String id) {
		return this.claim(id).thenApply(WorldApi::details).exceptionally(WorldApi::fail);
	}

	private CompletableFuture<JsonObject> claim(String id) {
		return this.send(this.request("/claims/" + id + "?builders=true", null).GET()).thenApply(MapApi::json);
	}

	private static RegionDetails details(JsonObject json) {
		List<GeoPos> polygon = new ArrayList<>();
		for (JsonElement point : json.getAsJsonArray("area")) {
			String[] lonLat = point.getAsString().split(",");
			polygon.add(new GeoPos(Double.parseDouble(lonLat[1].strip()), Double.parseDouble(lonLat[0].strip())));
		}
		List<String> builders = new ArrayList<>();
		if (json.get("builders") instanceof JsonArray array) {
			array.forEach(builder -> builders.add(name(builder.getAsJsonObject())));
			builders.removeIf(java.util.Objects::isNull);
		}
		JsonObject owner = json.get("owner") instanceof JsonObject object ? object : new JsonObject();
		String address = MapApi.string(json, "osmName");
		return new RegionDetails(region(json.get("id").getAsString(), json.get("finished").getAsBoolean(), MapApi.string(json, "name"), polygon),
				null, address != null ? address : MapApi.string(json, "city"), json.get("size").getAsDouble(), json.get("buildings").getAsInt(),
				MapApi.string(json, "description"), name(owner), List.copyOf(builders), false,
				json.get("buildTeam") instanceof JsonObject team ? MapApi.string(team, "name") : null, MapApi.string(json, "ownerId"));
	}

	private static String name(JsonObject user) {
		String username = MapApi.string(user, "username");
		return username != null ? username : MapApi.string(user, "minecraft");
	}

	/** @param token of the player at buildtheearth.net, as for the others below */
	CompletableFuture<Player> player(String token) {
		return this.send(this.request("/account", token).GET()).thenCompose(account -> {
			String id = MapApi.json(account).get("id").getAsString();
			return this.send(this.request("/users/" + id, token).GET()).thenApply(user -> {
				List<Team> teams = new ArrayList<>();
				for (JsonElement element : MapApi.json(user).getAsJsonArray("joinedBuildTeams")) {
					JsonObject team = element.getAsJsonObject();
					if (!(team.get("allowBuilderClaim") != null && team.get("allowBuilderClaim").isJsonPrimitive()
							&& !team.get("allowBuilderClaim").getAsBoolean())) {
						teams.add(new Team(team.get("id").getAsString(), team.get("name").getAsString()));
					}
				}
				return new Player(id, List.copyOf(teams));
			});
		}).exceptionally(WorldApi::fail);
	}

	CompletableFuture<RegionDetails> create(List<GeoPos> polygon, Team team, String token) {
		JsonObject body = new JsonObject();
		body.addProperty("team", team.id());
		body.add("area", area(polygon));
		body.addProperty("finished", false);
		// Else nobody sees it.
		body.addProperty("active", true);
		// The answers to saving leave out the team and the builders.
		return this.save("/claims", body, token).thenCompose(created -> this.details(created.get("id").getAsString()))
				.exceptionally(WorldApi::fail);
	}

	/**
	 * Changes a region of the player's own.
	 *
	 * @param changes "polygon" (as {@link MapApi#polygon}), "finished", "description"
	 */
	CompletableFuture<RegionDetails> change(String id, JsonObject changes, Player player, String token) {
		return this.owned(id, player).thenCompose(claim -> {
			JsonObject body = new JsonObject();
			// These two always: without a name it takes the address, and without an area it fails.
			body.addProperty("name", claim.get("name").getAsString());
			if (changes.has("polygon")) {
				List<GeoPos> polygon = new ArrayList<>();
				for (JsonElement point : changes.getAsJsonArray("polygon")) {
					polygon.add(new GeoPos(point.getAsJsonArray().get(0).getAsDouble(), point.getAsJsonArray().get(1).getAsDouble()));
				}
				body.add("area", area(polygon));
			} else {
				body.add("area", claim.get("area"));
			}
			for (String key : List.of("finished", "description")) {
				if (changes.has(key)) {
					body.add(key, changes.get(key));
				}
			}
			return this.save("/claims/" + id, body, token);
		}).thenCompose(changed -> this.details(id)).exceptionally(WorldApi::fail);
	}

	CompletableFuture<Void> delete(String id, Player player, String token) {
		return this.owned(id, player).thenCompose(claim -> this.send(this.request("/claims/" + id, token).DELETE()))
				.<Void>thenApply(response -> null).exceptionally(WorldApi::fail);
	}

	/** The region as it is now, if it is the player's own: the mod only changes those. */
	private CompletableFuture<JsonObject> owned(String id, Player player) {
		return this.claim(id).thenApply(claim -> {
			if (!player.id().equals(MapApi.string(claim, "ownerId"))) {
				throw new MapApi.Failure("FORBIDDEN", "Not the player's own");
			}
			return claim;
		});
	}

	private static JsonArray area(List<GeoPos> polygon) {
		JsonArray area = new JsonArray();
		for (GeoPos pos : polygon) {
			area.add(coordinate(pos.lon()) + ", " + coordinate(pos.lat()));
		}
		// Closed.
		area.add(area.get(0));
		return area;
	}

	/** Never as "1.0E-5". */
	private static String coordinate(double degrees) {
		return java.math.BigDecimal.valueOf(degrees).toPlainString();
	}

	private CompletableFuture<JsonObject> save(String path, JsonObject body, String token) {
		return this.send(this.request(path, token).timeout(SAVE_TIMEOUT).header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString(body.toString()))).thenApply(MapApi::json);
	}

	private HttpRequest.Builder request(String path, String token) {
		URI uri = URI.create(this.url + path);
		HttpRequest.Builder request = HttpRequest.newBuilder(uri).timeout(TIMEOUT).header("User-Agent", this.userAgent)
				.header("Accept", "application/json").header("Accept-Encoding", "gzip");
		if (token != null) {
			if (!MapApi.isSafe(uri)) {
				throw new MapApi.Failure(UNREACHABLE, "Not an encrypted connection: " + this.url);
			}
			request.header("Authorization", "Bearer " + token);
		}
		return request;
	}

	private CompletableFuture<HttpResponse<byte[]>> send(HttpRequest.Builder builder) {
		HttpRequest request = builder.build();
		return this.http.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray()).thenApply(response -> {
			int status = response.statusCode();
			if (status == 304 || status >= 200 && status < 300) {
				return response;
			}
			boolean saving = request.method().equals("POST");
			throw new MapApi.Failure(switch (status) {
				case 400 -> "INVALID_BODY";
				case 401 -> LOGIN_EXPIRED;
				case 403 -> saving ? TEAM_REFUSED : UNREACHABLE;
				case 404 -> "NOT_FOUND";
				case 500 -> saving ? BUSY : UNREACHABLE;
				default -> UNREACHABLE;
			}, "Status " + status);
		});
	}

	private static <T> T fail(Throwable error) {
		MapApi.Failure failure = MapApi.Failure.of(error);
		throw failure.code().equals(MapApi.UNREACHABLE) ? new MapApi.Failure(UNREACHABLE, failure.getMessage()) : failure;
	}
}
