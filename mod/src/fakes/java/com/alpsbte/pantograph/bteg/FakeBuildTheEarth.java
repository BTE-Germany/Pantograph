package com.alpsbte.pantograph.bteg;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.zip.GZIPOutputStream;

/** The API of buildtheearth.net as far as the mod knows it. */
public final class FakeBuildTheEarth implements AutoCloseable {

	public static final String TOKEN = "world-token";
	/** The player's id there. */
	public static final String PLAYER = "11111111-1111-4111-8111-111111111111";
	public static final String SOMEONE = "22222222-2222-4222-8222-222222222222";

	private final HttpServer server;
	public final String url;
	/** What was asked for, as "METHOD /path". */
	public final List<String> requests = new CopyOnWriteArrayList<>();
	/** By id. */
	public final Map<String, JsonObject> claims = new ConcurrentHashMap<>();
	/** Raw features to list, too. */
	final List<String> broken = new CopyOnWriteArrayList<>();

	public FakeBuildTheEarth() throws IOException {
		this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		this.url = "http://127.0.0.1:" + this.server.getAddress().getPort() + "/api/v1";
		this.server.createContext("/", this::handle);
		this.server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
		this.server.start();
	}

	/** @param area as ["lon, lat", ...] @return its id */
	public String add(String owner, String name, boolean finished, String area) {
		JsonObject claim = new JsonObject();
		String id = UUID.randomUUID().toString();
		claim.addProperty("id", id);
		claim.addProperty("ownerId", owner);
		claim.addProperty("name", name);
		claim.addProperty("finished", finished);
		claim.addProperty("active", true);
		claim.addProperty("team", "team-vienna");
		claim.add("description", null);
		claim.add("area", JsonParser.parseString(area));
		this.claims.put(id, claim);
		return id;
	}

	private void handle(HttpExchange exchange) throws IOException {
		try (exchange) {
			String request = exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath().replaceFirst("^/api/v1", "");
			this.requests.add(request);
			String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
			String authorization = exchange.getRequestHeaders().getFirst("Authorization");
			boolean isPublic = request.startsWith("GET /claims/");
			if (authorization != null ? !authorization.equals("Bearer " + TOKEN) : !isPublic) {
				answer(exchange, 401, new JsonObject());
				return;
			}
			JsonObject claim = this.claims.get(request.substring(request.lastIndexOf('/') + 1));
			switch (request) {
				case "GET /claims/geojson" -> this.list(exchange);
				case "GET /account" -> answer(exchange, 200, JsonParser.parseString("{\"id\": \"" + PLAYER + "\", \"username\": \"builder\"}"));
				case "GET /users/" + PLAYER -> answer(exchange, 200, JsonParser.parseString("""
						{"id": "%s", "joinedBuildTeams": [
							{"id": "team-closed", "name": "BTE Closed", "allowBuilderClaim": false},
							{"id": "team-vienna", "name": "BTE Vienna", "allowBuilderClaim": true},
							{"id": "team-alps", "name": "BTE Alps", "allowBuilderClaim": true}]}""".formatted(PLAYER)));
				case "POST /claims" -> {
					JsonObject wanted = JsonParser.parseString(body).getAsJsonObject();
					if (wanted.get("team").getAsString().equals("team-closed")) {
						answer(exchange, 403, new JsonObject());
						return;
					}
					String id = this.add(PLAYER, "Stephansplatz", false, wanted.get("area").toString());
					this.claims.get(id).add("team", wanted.get("team"));
					this.claims.get(id).add("active", wanted.get("active"));
					answer(exchange, 200, this.saved(this.claims.get(id)));
				}
				default -> {
					if (claim == null) {
						answer(exchange, 404, new JsonObject());
						return;
					}
					switch (exchange.getRequestMethod()) {
						case "GET" -> answer(exchange, 200, details(claim));
						case "DELETE" -> answer(exchange, 200, this.claims.remove(claim.get("id").getAsString()));
						default -> {
							JsonObject changes = JsonParser.parseString(body).getAsJsonObject();
							if (!changes.has("area")) {
								answer(exchange, 500, new JsonObject());
								return;
							}
							claim.addProperty("name", "Named after the address");
							changes.entrySet().forEach(change -> claim.add(change.getKey(), change.getValue()));
							answer(exchange, 200, this.saved(claim));
						}
					}
				}
			}
		}
	}

	/** Without the team and the owner. */
	private JsonObject saved(JsonObject claim) {
		JsonObject json = claim.deepCopy();
		json.remove("team");
		return json;
	}

	private static JsonObject details(JsonObject claim) {
		JsonObject json = claim.deepCopy();
		json.addProperty("size", 4321);
		json.addProperty("buildings", 7);
		json.addProperty("city", "Vienna");
		json.addProperty("osmName", "Stephansplatz 1, Vienna, Austria");
		String owner = claim.get("ownerId").getAsString();
		json.add("owner", JsonParser.parseString("{\"id\": \"" + owner + "\", \"username\": \"" + (owner.equals(PLAYER) ? "builder" : "someone") + "\"}"));
		json.add("builders", JsonParser.parseString("[{\"id\": \"3\", \"username\": \"helper\"}, {\"id\": \"4\", \"minecraft\": \"Steve\"}]"));
		JsonObject team = new JsonObject();
		team.addProperty("name", claim.get("team").getAsString().equals("team-alps") ? "BTE Alps" : "BTE Vienna");
		json.add("buildTeam", team);
		json.remove("team");
		return json;
	}

	private void list(HttpExchange exchange) throws IOException {
		JsonArray features = new JsonArray();
		for (JsonObject claim : this.claims.values()) {
			if (claim.get("active").getAsBoolean()) {
				JsonArray ring = new JsonArray();
				for (JsonElement point : claim.getAsJsonArray("area")) {
					ring.add(JsonParser.parseString("[" + point.getAsString() + "]"));
				}
				if (!ring.get(0).equals(ring.get(ring.size() - 1))) {
					ring.add(ring.get(0));
				}
				JsonObject feature = JsonParser.parseString("{\"type\": \"Feature\", \"geometry\": {\"type\": \"Polygon\", \"coordinates\": [" + ring
						+ "]}, \"properties\": {\"id\": " + claim.get("id") + ", \"finished\": " + claim.get("finished") + "}}").getAsJsonObject();
				features.add(feature);
			}
		}
		this.broken.forEach(feature -> features.add(JsonParser.parseString(feature)));
		byte[] json = ("{\"type\": \"FeatureCollection\", \"features\": " + features + "}").getBytes(StandardCharsets.UTF_8);
		String etag = "W/\"" + java.util.Arrays.hashCode(json) + "\"";
		if (etag.equals(exchange.getRequestHeaders().getFirst("If-None-Match"))) {
			exchange.sendResponseHeaders(304, -1);
			return;
		}
		ByteArrayOutputStream packed = new ByteArrayOutputStream();
		try (GZIPOutputStream gzip = new GZIPOutputStream(packed)) {
			gzip.write(json);
		}
		exchange.getResponseHeaders().set("Content-Encoding", "gzip");
		exchange.getResponseHeaders().set("ETag", etag);
		exchange.sendResponseHeaders(200, packed.size());
		exchange.getResponseBody().write(packed.toByteArray());
	}

	private static void answer(HttpExchange exchange, int status, JsonElement json) throws IOException {
		byte[] body = json.toString().getBytes(StandardCharsets.UTF_8);
		exchange.sendResponseHeaders(status, body.length);
		exchange.getResponseBody().write(body);
	}

	@Override
	public void close() {
		this.server.stop(0);
	}
}
