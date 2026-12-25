package com.alpsbte.pantograph.bteg;

import com.alpsbte.pantograph.Pantograph;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * The player's login at BTE Germany's Keycloak, for one website. The player logs in in their browser; Keycloak sends it back
 * to a port this opens on the loopback address (authorization code flow with PKCE, RFC 8252). What keeps the player logged
 * in is in a file outside the game's folder, so it doesn't get around with a shared instance or its config. Thread-safe.
 */
final class Account implements AutoCloseable {

	/** The codes of the {@link MapApi.Failure}s of a login, besides the API's. */
	static final String LOGIN_REQUIRED = "LOGIN_REQUIRED";
	static final String LOGIN_CANCELLED = "LOGIN_CANCELLED";
	static final String LOGIN_TIMEOUT = "LOGIN_TIMEOUT";
	static final String LOGIN_FAILED = "LOGIN_FAILED";
	/** The same for {@link #providerToken}: the player hasn't connected the provider to their account. */
	static final String PROVIDER_NOT_LINKED = "WORLD_NOT_LINKED";
	/** Keycloak isn't set up to hand out the provider's tokens to the mod. */
	static final String PROVIDER_NOT_ALLOWED = "WORLD_NOT_ALLOWED";

	private static final Duration LOGIN_TIME = Duration.ofMinutes(5);
	private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(20);
	/** A token about to expire isn't used anymore. */
	private static final long EXPIRY_MARGIN_MILLIS = 30_000;
	private static final SecureRandom RANDOM = new SecureRandom();

	/**
	 * @param issuer   the Keycloak realm to use instead of the one the website names; empty for that one
	 * @param clientId the same for the client
	 * @param finished what the browser shows after the login
	 * @param failed   what it shows if that didn't work
	 */
	record Settings(String website, String issuer, String clientId, Path sessionFile, String userAgent, String finished, String failed) {}

	/** Where the realm's endpoints are. {@code revoke} may be null. */
	private record Provider(String issuer, String clientId, URI authorize, URI token, URI revoke) {}

	private final Settings settings;
	private final HttpClient http;
	private Provider provider;
	private String refreshToken;
	private String accessToken;
	private long accessTokenUntil;
	/** The login waiting for the browser, or null. */
	private CompletableFuture<String> pendingCode;
	/** Counts the logins and logouts, so an answer that comes late doesn't undo one. */
	private int session = 0;

	Account(Settings settings, HttpClient http) {
		this.settings = settings;
		this.http = http;
		this.refreshToken = this.readSession();
	}

	/** Whether there is a login, as far as is known without asking Keycloak. */
	synchronized boolean loggedIn() {
		return this.refreshToken != null || this.accessToken != null;
	}

	synchronized boolean loggingIn() {
		return this.pendingCode != null;
	}

	/**
	 * Has the player log in in their browser.
	 *
	 * @param provider the identity provider to log in with (its alias in Keycloak), even if the browser is still logged in; or
	 *                 null to let the player choose
	 * @param browser  opens a page
	 */
	CompletableFuture<Void> login(String provider, Consumer<URI> browser) {
		CompletableFuture<String> code = new CompletableFuture<>();
		synchronized (this) {
			if (this.pendingCode != null) {
				this.pendingCode.completeExceptionally(new MapApi.Failure(LOGIN_CANCELLED, "Another login was started"));
			}
			this.pendingCode = code;
		}
		return this.inBackground(() -> {
			try {
				this.logIn(provider, browser, code);
				return null;
			} finally {
				synchronized (this) {
					if (this.pendingCode == code) {
						this.pendingCode = null;
					}
				}
			}
		});
	}

	void cancelLogin() {
		synchronized (this) {
			if (this.pendingCode != null) {
				this.pendingCode.completeExceptionally(new MapApi.Failure(LOGIN_CANCELLED, "Cancelled"));
			}
		}
	}

	private void logIn(String identityProvider, Consumer<URI> browser, CompletableFuture<String> code) throws IOException, InterruptedException {
		Provider provider = this.provider();
		String verifier = random(32);
		String state = random(24);
		HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
		try {
			String redirect = "http://127.0.0.1:" + server.getAddress().getPort() + "/callback";
			server.createContext("/", exchange -> this.callback(exchange, state, code));
			server.start();
			Map<String, String> query = new LinkedHashMap<>();
			query.put("response_type", "code");
			query.put("client_id", provider.clientId());
			query.put("redirect_uri", redirect);
			// offline_access: stays logged in after the browser's session has ended.
			query.put("scope", "openid offline_access");
			query.put("state", state);
			query.put("code_challenge", challenge(verifier));
			query.put("code_challenge_method", "S256");
			if (identityProvider != null) {
				query.put("kc_idp_hint", identityProvider);
				query.put("prompt", "login");
			}
			String separator = provider.authorize().getQuery() == null ? "?" : "&";
			browser.accept(URI.create(provider.authorize() + separator + form(query)));

			String granted;
			try {
				granted = code.get(LOGIN_TIME.toMillis(), TimeUnit.MILLISECONDS);
			} catch (TimeoutException e) {
				throw new MapApi.Failure(LOGIN_TIMEOUT, "No login in time");
			} catch (ExecutionException e) {
				throw MapApi.Failure.of(e.getCause());
			}
			JsonObject tokens = this.token(provider, Map.of("grant_type", "authorization_code", "code", granted, "redirect_uri", redirect,
					"code_verifier", verifier));
			synchronized (this) {
				this.session++;
				this.refreshToken = null;
				this.keep(tokens);
			}
		} finally {
			// Lets the answer to the browser out first.
			server.stop(1);
		}
	}

	private void callback(HttpExchange exchange, String state, CompletableFuture<String> code) throws IOException {
		try (exchange) {
			Map<String, String> query = query(exchange.getRequestURI().getRawQuery());
			boolean ours = exchange.getRequestMethod().equals("GET") && exchange.getRequestURI().getPath().equals("/callback")
					&& MessageDigest.isEqual(state.getBytes(StandardCharsets.UTF_8), query.getOrDefault("state", "").getBytes(StandardCharsets.UTF_8));
			if (!ours) {
				// Another page guessing the port, or the browser asking for an icon.
				exchange.sendResponseHeaders(404, -1);
				return;
			}
			String granted = query.get("code");
			byte[] page = page(granted != null ? this.settings.finished() : this.settings.failed()).getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
			exchange.getResponseHeaders().set("Cache-Control", "no-store");
			exchange.getResponseHeaders().set("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'");
			exchange.getResponseHeaders().set("Referrer-Policy", "no-referrer");
			exchange.sendResponseHeaders(200, page.length);
			exchange.getResponseBody().write(page);
			if (granted != null) {
				code.complete(granted);
			} else {
				boolean denied = "access_denied".equals(query.get("error"));
				code.completeExceptionally(new MapApi.Failure(denied ? LOGIN_CANCELLED : LOGIN_FAILED, "Keycloak answered " + query.get("error")));
			}
		}
	}

	private static String page(String message) {
		String text = message.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
		return "<!doctype html><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width\"><title>Pantograph</title>"
				+ "<style>body{margin:0;min-height:100vh;display:grid;place-items:center;background:#101418;color:#fff;"
				+ "font:18px system-ui,sans-serif;text-align:center}p{padding:24px;max-width:32em}</style><p>" + text + "</p>";
	}

	/** A token to act as the player with. Fails with {@link #LOGIN_REQUIRED} if they aren't logged in (anymore). */
	CompletableFuture<String> accessToken() {
		return this.inBackground(this::validToken);
	}

	/**
	 * The player's token at an identity provider they are connected to, which Keycloak keeps ("Store tokens") and renews. Needs
	 * the role "read-token" of Keycloak's client "broker", and in newer versions that the mod's client may have it, too.
	 */
	CompletableFuture<String> providerToken(String alias) {
		return this.inBackground(() -> {
			String token = this.validToken();
			URI uri = safe(this.provider().issuer() + "/broker/" + URLEncoder.encode(alias, StandardCharsets.UTF_8) + "/token");
			HttpResponse<String> response = this.http.send(HttpRequest.newBuilder(uri).timeout(REQUEST_TIMEOUT)
					.header("User-Agent", this.settings.userAgent()).header("Accept", "application/json").header("Authorization", "Bearer " + token)
					.GET().build(), HttpResponse.BodyHandlers.ofString());
			String answer = "Keycloak answered " + response.statusCode() + " for " + alias;
			switch (response.statusCode()) {
				case 200 -> {
					return JsonParser.parseString(response.body()).getAsJsonObject().get("access_token").getAsString();
				}
				case 400 -> {
					if (response.body().contains("not associated")) {
						throw new MapApi.Failure(PROVIDER_NOT_LINKED, answer);
					}
					// "Invalid token", or the provider's tokens aren't kept.
					this.refused(token);
					throw new MapApi.Failure(PROVIDER_NOT_ALLOWED, answer + ": " + response.body());
				}
				case 401, 403 -> throw new MapApi.Failure(PROVIDER_NOT_ALLOWED, answer + ": " + response.body());
				// None kept since the player last logged in with it, or it can't be renewed anymore.
				case 404, 502 -> throw new MapApi.Failure(WorldApi.LOGIN_EXPIRED, answer);
				default -> throw new IOException(answer);
			}
		});
	}

	/** Where the player connects identity providers to their account. */
	CompletableFuture<URI> linkedAccountsPage() {
		return this.inBackground(() -> safe(this.provider().issuer() + "/account/account-security/linked-accounts"));
	}

	/** One at a time: Keycloak may accept each refresh token only once. */
	private synchronized String validToken() throws IOException, InterruptedException {
		if (this.accessToken != null && System.currentTimeMillis() < this.accessTokenUntil) {
			return this.accessToken;
		}
		this.accessToken = null;
		if (this.refreshToken == null) {
			throw new MapApi.Failure(LOGIN_REQUIRED, "Not logged in");
		}
		int before = this.session;
		JsonObject tokens;
		try {
			tokens = this.token(this.provider(), Map.of("grant_type", "refresh_token", "refresh_token", this.refreshToken));
		} catch (MapApi.Failure e) {
			if (e.code().equals(LOGIN_REQUIRED) && before == this.session) {
				this.forget();
			}
			throw e;
		}
		this.keep(tokens);
		return this.accessToken;
	}

	/** The website didn't accept the token: gets a new one next time. */
	synchronized void refused(String token) {
		if (token.equals(this.accessToken)) {
			this.accessToken = null;
		}
	}

	/** Forgets the login, and has Keycloak forget it too. */
	void logout() {
		String token;
		synchronized (this) {
			token = this.refreshToken;
			this.session++;
			this.forget();
		}
		if (token == null) {
			return;
		}
		this.inBackground(() -> {
			Provider provider = this.provider();
			if (provider.revoke() != null) {
				this.post(provider.revoke(), Map.of("client_id", provider.clientId(), "token", token, "token_type_hint", "refresh_token"));
			}
			return null;
		}).exceptionally(e -> {
			Pantograph.LOGGER.warn("Could not end the login at Keycloak: {}", MapApi.Failure.of(e).getMessage());
			return null;
		});
	}

	@Override
	public void close() {
		this.cancelLogin();
	}

	private void forget() {
		this.refreshToken = null;
		this.accessToken = null;
		try {
			Files.deleteIfExists(this.settings.sessionFile());
		} catch (IOException e) {
			Pantograph.LOGGER.warn("Could not delete the login", e);
		}
	}

	private void keep(JsonObject tokens) {
		this.accessToken = tokens.get("access_token").getAsString();
		long seconds = tokens.has("expires_in") ? tokens.get("expires_in").getAsLong() : 60;
		this.accessTokenUntil = System.currentTimeMillis() + Math.max(5_000, seconds * 1000 - EXPIRY_MARGIN_MILLIS);
		if (tokens.has("refresh_token") && !tokens.get("refresh_token").getAsString().equals(this.refreshToken)) {
			this.refreshToken = tokens.get("refresh_token").getAsString();
			this.writeSession();
		}
	}

	// Keycloak

	private synchronized Provider provider() throws IOException, InterruptedException {
		if (this.provider != null) {
			return this.provider;
		}
		String issuer = this.settings.issuer();
		String clientId = this.settings.clientId();
		if (issuer.isEmpty() || clientId.isEmpty()) {
			JsonObject config = this.get(URI.create(this.settings.website() + "/api/mod/config"));
			issuer = issuer.isEmpty() ? config.get("issuer").getAsString() : issuer;
			clientId = clientId.isEmpty() ? config.get("clientId").getAsString() : clientId;
		}
		safe(issuer);
		JsonObject discovered = this.get(URI.create(issuer + "/.well-known/openid-configuration"));
		if (!issuer.equals(discovered.get("issuer").getAsString())) {
			throw new IOException("The realm calls itself " + discovered.get("issuer"));
		}
		this.provider = new Provider(issuer, clientId, safe(discovered.get("authorization_endpoint").getAsString()),
				safe(discovered.get("token_endpoint").getAsString()),
				discovered.has("revocation_endpoint") ? safe(discovered.get("revocation_endpoint").getAsString()) : null);
		return this.provider;
	}

	/** Passwords and tokens only go over encrypted connections, or stay on this computer. */
	private static URI safe(String url) throws IOException {
		URI uri = URI.create(url);
		if (!MapApi.isSafe(uri)) {
			throw new IOException("Not an encrypted connection: " + url);
		}
		return uri;
	}

	private JsonObject get(URI uri) throws IOException, InterruptedException {
		HttpResponse<String> response = this.http.send(HttpRequest.newBuilder(uri).timeout(REQUEST_TIMEOUT)
				.header("User-Agent", this.settings.userAgent()).GET().build(), HttpResponse.BodyHandlers.ofString());
		if (response.statusCode() == 404) {
			throw new MapApi.Failure(MapApi.UNSUPPORTED, uri + " doesn't exist");
		}
		if (response.statusCode() == 503) {
			throw new MapApi.Failure("LOGIN_UNAVAILABLE", uri + " answered 503");
		}
		if (response.statusCode() != 200) {
			throw new IOException(uri + " answered " + response.statusCode());
		}
		return JsonParser.parseString(response.body()).getAsJsonObject();
	}

	private HttpResponse<String> post(URI uri, Map<String, String> fields) throws IOException, InterruptedException {
		return this.http.send(HttpRequest.newBuilder(uri).timeout(REQUEST_TIMEOUT).header("User-Agent", this.settings.userAgent())
				.header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(form(fields))).build(),
				HttpResponse.BodyHandlers.ofString());
	}

	private JsonObject token(Provider provider, Map<String, String> grant) throws IOException, InterruptedException {
		Map<String, String> fields = new HashMap<>(grant);
		fields.put("client_id", provider.clientId());
		HttpResponse<String> response = this.post(provider.token(), fields);
		if (response.statusCode() == 200) {
			return JsonParser.parseString(response.body()).getAsJsonObject();
		}
		if (response.statusCode() >= 500 || response.statusCode() == 429) {
			throw new IOException("Keycloak answered " + response.statusCode());
		}
		// Expired, or ended in the player's Keycloak account.
		boolean refresh = "refresh_token".equals(grant.get("grant_type"));
		throw new MapApi.Failure(refresh ? LOGIN_REQUIRED : LOGIN_FAILED, "Keycloak answered " + response.statusCode());
	}

	// The file that keeps the player logged in

	private String readSession() {
		try {
			if (!Files.isRegularFile(this.settings.sessionFile())) {
				return null;
			}
			JsonObject json = JsonParser.parseString(Files.readString(this.settings.sessionFile())).getAsJsonObject();
			// Never sent anywhere but where it is from.
			boolean here = json.get("website").getAsString().equals(this.settings.website()) && json.get("issuer").getAsString().equals(this.settings.issuer())
					&& json.get("clientId").getAsString().equals(this.settings.clientId());
			return here ? json.get("refreshToken").getAsString() : null;
		} catch (IOException | RuntimeException e) {
			Pantograph.LOGGER.warn("Could not read the login: {}", e.toString());
			return null;
		}
	}

	private void writeSession() {
		JsonObject json = new JsonObject();
		json.addProperty("website", this.settings.website());
		json.addProperty("issuer", this.settings.issuer());
		json.addProperty("clientId", this.settings.clientId());
		json.addProperty("refreshToken", this.refreshToken);
		Path file = this.settings.sessionFile();
		try {
			Files.createDirectories(file.getParent());
			boolean posix = file.getFileSystem().supportedFileAttributeViews().contains("posix");
			// Private from the start; Windows' temporary files and home folders are the user's own anyway.
			Path part = posix
					? Files.createTempFile(file.getParent(), "session", null, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
					: Files.createTempFile(file.getParent(), "session", null);
			Files.writeString(part, json.toString());
			Files.move(part, file, StandardCopyOption.REPLACE_EXISTING);
		} catch (IOException e) {
			Pantograph.LOGGER.warn("Could not keep the login: {}", e.toString());
		}
	}

	// Helpers

	private interface Task<T> {
		T run() throws IOException, InterruptedException;
	}

	private <T> CompletableFuture<T> inBackground(Task<T> task) {
		return CompletableFuture.supplyAsync(() -> {
			try {
				return task.run();
			} catch (IOException | JsonParseException | IllegalStateException | IllegalArgumentException | NullPointerException e) {
				Pantograph.LOGGER.warn("BTE Germany login: {}", e.toString());
				throw new MapApi.Failure(MapApi.UNREACHABLE, e.toString());
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new CompletionException(e);
			}
		}, task1 -> Thread.ofVirtual().name("Pantograph login").start(task1));
	}

	private static String random(int bytes) {
		byte[] random = new byte[bytes];
		RANDOM.nextBytes(random);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(random);
	}

	private static String challenge(String verifier) {
		try {
			byte[] hash = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
			return Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	private static String form(Map<String, String> fields) {
		return fields.entrySet().stream().map(field -> field.getKey() + "=" + URLEncoder.encode(field.getValue(), StandardCharsets.UTF_8))
				.collect(Collectors.joining("&"));
	}

	private static Map<String, String> query(String raw) {
		Map<String, String> query = new HashMap<>();
		for (String field : raw == null ? new String[0] : raw.split("&")) {
			int equals = field.indexOf('=');
			if (equals > 0) {
				try {
					query.put(field.substring(0, equals), URLDecoder.decode(field.substring(equals + 1), StandardCharsets.UTF_8));
				} catch (IllegalArgumentException e) {
					// not ours
				}
			}
		}
		return query;
	}
}
