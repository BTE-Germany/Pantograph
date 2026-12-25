package com.alpsbte.pantograph.bteg;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.zip.GZIPOutputStream;

/** BTE Germany's map and its Keycloak in one, as far as the mod knows them. */
public final class FakeWebsite implements AutoCloseable {

	private final HttpServer server;
	public final String url;
	/** What was asked for, as "METHOD /path". */
	public final List<String> requests = new CopyOnWriteArrayList<>();
	/** By id. */
	public final Map<String, JsonObject> regions = new ConcurrentHashMap<>();
	private volatile int version = 1;
	private String challenge;
	private int tokens = 0;
	/** The one refresh token that is good; each is good for one use. */
	public volatile String refreshToken;
	/** The one access token that is good. */
	volatile String accessToken;
	volatile int expiresIn = 300;
	public volatile boolean trialPlot = false;
	/** What Keycloak answers to those who ask for the player's token at buildtheearth.net. */
	private volatile int brokerStatus = 200;
	private volatile String brokerMessage;

	public FakeWebsite() throws IOException {
		this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		this.url = "http://127.0.0.1:" + this.server.getAddress().getPort();
		this.server.createContext("/", this::handle);
		this.server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
		this.server.start();
	}

	/** @param polygon as [[lat, lon], ...] @return its id */
	public String add(String type, boolean finished, String city, String polygon) {
		String id = UUID.randomUUID().toString();
		JsonObject region = new JsonObject();
		region.addProperty("id", id);
		region.addProperty("type", type);
		region.addProperty("finished", finished);
		region.addProperty("city", city);
		region.addProperty("description", "");
		region.add("polygon", JsonParser.parseString(polygon));
		this.regions.put(id, region);
		this.version++;
		return id;
	}

	/** Has Keycloak not hand out the player's token at buildtheearth.net; or with 200 hand it out again. */
	public void brokerAnswer(int status, String message) {
		this.brokerStatus = status;
		this.brokerMessage = message;
	}

	/** What the player's browser does: opens the login page, logs in there, and is sent back to the mod. */
	public void browse(URI uri) {
		Map<String, String> query = query(uri.getRawQuery());
		this.challenge = query.get("code_challenge");
		get(URI.create(query.get("redirect_uri") + "?state=" + query.get("state") + "&code=the-code"));
	}

	static int get(URI uri) {
		try (HttpClient http = HttpClient.newHttpClient()) {
			return http.send(HttpRequest.newBuilder(uri).build(), HttpResponse.BodyHandlers.ofString()).statusCode();
		} catch (IOException | InterruptedException e) {
			throw new IllegalStateException(e);
		}
	}

	private void handle(HttpExchange exchange) throws IOException {
		try (exchange) {
			String request = exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath();
			this.requests.add(request);
			String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
			String authorization = exchange.getRequestHeaders().getFirst("Authorization");
			boolean player = this.accessToken != null && ("Bearer " + this.accessToken).equals(authorization);
			String path = exchange.getRequestURI().getPath();
			JsonObject region = this.regions.get(path.substring(path.lastIndexOf('/') + 1));
			if (authorization != null && !player) {
				answer(exchange, 401, error("INVALID_TOKEN"));
				return;
			}
			switch (request) {
				case "GET /api/mod/config" -> {
					JsonObject json = new JsonObject();
					json.addProperty("issuer", this.url + "/realms/test");
					json.addProperty("clientId", "pantograph");
					answer(exchange, 200, json);
				}
				case "GET /realms/test/.well-known/openid-configuration" -> {
					JsonObject json = new JsonObject();
					json.addProperty("issuer", this.url + "/realms/test");
					json.addProperty("authorization_endpoint", this.url + "/realms/test/auth");
					json.addProperty("token_endpoint", this.url + "/realms/test/token");
					json.addProperty("revocation_endpoint", this.url + "/realms/test/revoke");
					answer(exchange, 200, json);
				}
				case "POST /realms/test/token" -> this.token(exchange, query(body));
				case "POST /realms/test/revoke" -> {
					if (query(body).get("token").equals(this.refreshToken)) {
						this.refreshToken = null;
					}
					answer(exchange, 200, new JsonObject());
				}
				case "GET /realms/test/broker/buildtheearth/token" -> {
					JsonObject json = new JsonObject();
					json.addProperty(this.brokerStatus == 200 ? "access_token" : "errorMessage", this.brokerStatus == 200 ? "world-token" : this.brokerMessage);
					answer(exchange, this.brokerStatus, json);
				}
				case "GET /api/mod/me" -> {
					JsonObject json = new JsonObject();
					json.addProperty("username", "Builder");
					json.addProperty("canCreate", true);
					json.addProperty("canEditAll", false);
					answer(exchange, player ? 200 : 401, player ? json : error("LOGIN_REQUIRED"));
				}
				case "GET /api/mod/regions" -> this.list(exchange);
				case "POST /api/mod/regions" -> {
					JsonObject wanted = JsonParser.parseString(body).getAsJsonObject();
					if (this.trialPlot && !wanted.get("force").getAsBoolean()) {
						answer(exchange, 409, error("TRIAL_PLOT_CONFLICT"));
						return;
					}
					if (!player) {
						answer(exchange, 401, error("LOGIN_REQUIRED"));
						return;
					}
					String id = this.add("default", false, "Neustadt", wanted.get("polygon").toString());
					answer(exchange, 201, details(this.regions.get(id), true));
				}
				default -> {
					if (region == null) {
						exchange.sendResponseHeaders(404, -1);
					} else {
						this.one(exchange, region, body, player);
					}
				}
			}
		}
	}

	private void one(HttpExchange exchange, JsonObject region, String body, boolean player) throws IOException {
		String method = exchange.getRequestMethod();
		if (!method.equals("GET") && !player) {
			answer(exchange, 401, error("LOGIN_REQUIRED"));
			return;
		}
		if (method.equals("PATCH")) {
			JsonParser.parseString(body).getAsJsonObject().entrySet().forEach(change -> region.add(change.getKey(), change.getValue()));
			this.version++;
		} else if (method.equals("DELETE")) {
			this.regions.remove(region.get("id").getAsString());
			this.version++;
			exchange.sendResponseHeaders(204, -1);
			return;
		}
		answer(exchange, 200, details(region, player));
	}

	private static JsonObject details(JsonObject region, boolean canEdit) {
		JsonObject json = region.deepCopy();
		json.addProperty("state", "Hessen");
		json.add("address", null);
		json.addProperty("area", 1234.5);
		json.addProperty("buildings", 3);
		json.addProperty("creator", "Builder");
		json.add("builders", new JsonArray());
		json.addProperty("canEdit", canEdit);
		return json;
	}

	private void token(HttpExchange exchange, Map<String, String> form) throws IOException {
		boolean good = form.get("client_id").equals("pantograph") && switch (form.get("grant_type")) {
			case "authorization_code" -> form.get("code").equals("the-code") && sha256(form.get("code_verifier")).equals(this.challenge);
			case "refresh_token" -> form.get("refresh_token").equals(this.refreshToken);
			default -> false;
		};
		if (!good) {
			answer(exchange, 400, error("invalid_grant"));
			return;
		}
		this.tokens++;
		this.accessToken = "access-" + this.tokens;
		this.refreshToken = "refresh-" + this.tokens;
		JsonObject json = new JsonObject();
		json.addProperty("access_token", this.accessToken);
		json.addProperty("refresh_token", this.refreshToken);
		json.addProperty("expires_in", this.expiresIn);
		answer(exchange, 200, json);
	}

	private void list(HttpExchange exchange) throws IOException {
		String etag = "\"v" + this.version + "\"";
		if (etag.equals(exchange.getRequestHeaders().getFirst("If-None-Match"))) {
			exchange.sendResponseHeaders(304, -1);
			return;
		}
		JsonArray regions = new JsonArray();
		this.regions.values().forEach(regions::add);
		JsonObject json = new JsonObject();
		json.add("regions", regions);
		ByteArrayOutputStream packed = new ByteArrayOutputStream();
		try (GZIPOutputStream gzip = new GZIPOutputStream(packed)) {
			gzip.write(json.toString().getBytes(StandardCharsets.UTF_8));
		}
		exchange.getResponseHeaders().set("Content-Encoding", "gzip");
		exchange.getResponseHeaders().set("ETag", etag);
		exchange.sendResponseHeaders(200, packed.size());
		exchange.getResponseBody().write(packed.toByteArray());
	}

	private static JsonObject error(String code) {
		JsonObject json = new JsonObject();
		json.addProperty("error", code);
		return json;
	}

	private static void answer(HttpExchange exchange, int status, JsonObject json) throws IOException {
		byte[] body = json.toString().getBytes(StandardCharsets.UTF_8);
		exchange.sendResponseHeaders(status, body.length);
		exchange.getResponseBody().write(body);
	}

	private static String sha256(String text) {
		try {
			return Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
		} catch (java.security.NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	static Map<String, String> query(String raw) {
		Map<String, String> query = new HashMap<>();
		for (String field : raw.split("&")) {
			String[] parts = field.split("=", 2);
			query.put(parts[0], URLDecoder.decode(parts[1], StandardCharsets.UTF_8));
		}
		return query;
	}


	@Override
	public void close() {
		this.server.stop(0);
	}
}
