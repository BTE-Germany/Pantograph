package com.alpsbte.pantograph.bteg;

import com.alpsbte.pantograph.Pantograph;
import com.alpsbte.pantograph.config.PantographConfig;
import com.alpsbte.pantograph.map.MapActions;
import com.alpsbte.pantograph.map.MapView;
import com.alpsbte.pantograph.projection.GeoPos;
import com.alpsbte.pantograph.server.Selections;
import com.alpsbte.pantograph.tiles.MapLayer;
import com.alpsbte.pantograph.tiles.TileKey;
import com.alpsbte.pantograph.tiles.TileSource;
import com.google.gson.JsonObject;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Function;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

/**
 * The regions of BTE Germany's map and the player's login there. They are asked for while something shows them, and again
 * from time to time for others' changes. Render thread only, except {@link #layer}.
 */
public final class Regions {

	/** Id of the layer that shows them, followed by its revision. */
	public static final String LAYER_PREFIX = "bteg-regions-";
	private static final int MAX_ZOOM = 21;
	private static final long RETRY_MILLIS = 30_000;
	/** The error codes there are texts for. */
	private static final Set<String> KNOWN_ERRORS = Set.of(MapApi.UNREACHABLE, MapApi.UNSUPPORTED, Account.LOGIN_REQUIRED, Account.LOGIN_CANCELLED,
			Account.LOGIN_TIMEOUT, Account.LOGIN_FAILED, "LOGIN_UNAVAILABLE", "INVALID_TOKEN", "INVALID_BODY", "INVALID_POLYGON", "SELF_INTERSECTING",
			"MINECRAFT_NOT_LINKED", "FORBIDDEN", "NOT_FOUND", "TRIAL_PLOT_CONFLICT", "INTERNAL");

	/** The regions as drawn: each change has a new revision, so tiles of the last one aren't mixed in. */
	private record Shown(int revision, List<Region> regions, MapLayer layer) {}

	private static volatile Shown shown = new Shown(0, List.of(), null);
	private static HttpClient http;
	private static MapApi api;
	private static Account account;
	/** Counts the configurations, so late answers of the last website are dropped. */
	private static int generation = 0;
	private static String etag;
	private static boolean loaded = false;
	private static boolean loading = false;
	private static long nextLoad = 0;
	/** Why the last try to load failed, or null. */
	private static MapApi.Failure failure;
	private static MapApi.Profile profile;
	private static boolean profileLoading = false;

	private Regions() {}

	/** Uses the website of the config; everything known of the last one is forgotten. Its login is kept for next time. */
	public static void configure(PantographConfig.BteGermany settings) {
		configure(settings, Path.of(System.getProperty("user.home")).resolve(".pantograph").resolve("bteg-session.json"));
	}

	/** @param sessionFile where the login is kept; the game test has its own */
	public static void configure(PantographConfig.BteGermany settings, Path sessionFile) {
		generation++;
		close();
		// Never follows redirects: a token must not go anywhere else. And not HTTP/2: asking a local development server for
		// it (with an upgrade) makes Next.js drop the connection.
		http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(10))
				.followRedirects(HttpClient.Redirect.NEVER).build();
		api = new MapApi(settings.url, http, Pantograph.userAgent());
		account = new Account(new Account.Settings(settings.url, settings.issuer, settings.clientId, sessionFile, Pantograph.userAgent(),
				Component.translatable("pantograph.bteg.login.page_done").getString(),
				Component.translatable("pantograph.bteg.login.page_failed").getString()), http);
		etag = null;
		loaded = false;
		loading = false;
		nextLoad = 0;
		failure = null;
		profile = null;
		profileLoading = false;
		RegionEditor.stopWaiting();
		RegionPanel.close();
		show(List.of());
	}

	public static void close() {
		if (account != null) {
			account.close();
		}
		if (http != null) {
			http.shutdownNow();
		}
	}

	private static PantographConfig.BteGermany settings() {
		return Pantograph.config().bteGermany;
	}

	// Loading and showing them

	/** Loads the regions if it's time; to be called whenever they are drawn. */
	public static void refresh() {
		if (!settings().show || api == null) {
			return;
		}
		if (profile == null && !profileLoading && failure == null && account.loggedIn()) {
			loadProfile(false);
		}
		long now = System.currentTimeMillis();
		if (loading || now < nextLoad) {
			return;
		}
		loading = true;
		answer(api.regions(etag), listing -> {
			loading = false;
			loaded = true;
			failure = null;
			nextLoad = System.currentTimeMillis() + settings().refreshSeconds * 1000L;
			etag = listing.etag();
			if (listing.regions() != null) {
				show(listing.regions());
			}
		}, problem -> {
			loading = false;
			if (failure == null) {
				Pantograph.LOGGER.warn("Could not load BTE Germany's regions: {} {}", problem.code(), problem.getMessage());
			}
			failure = problem;
			nextLoad = System.currentTimeMillis() + RETRY_MILLIS;
		});
	}

	/** Loads them the next time they are drawn, changed or not. */
	public static void reload() {
		etag = null;
		nextLoad = 0;
		failure = null;
	}

	/** They look different now. */
	static void redraw() {
		show(shown.regions());
	}

	private static void show(List<Region> regions) {
		int revision = shown.revision() + 1;
		if (shown.layer() != null) {
			Pantograph.closeTiles(shown.layer().id());
		}
		if (regions.isEmpty()) {
			shown = new Shown(revision, regions, null);
			return;
		}
		String id = LAYER_PREFIX + revision;
		boolean fill = settings().fill;
		// Asked for every tile in every frame.
		Map<TileKey, Boolean> near = new ConcurrentHashMap<>();
		TileSource source = TileSource.of(new TileSource.Drawn((cache, client, agent) -> new RegionTileMaker(() -> regions, () -> fill),
				key -> near.computeIfAbsent(key, tile -> regions.stream().anyMatch(region -> region.near(tile, RegionTileMaker.MARGIN)))), id, MAX_ZOOM);
		shown = new Shown(revision, regions, new MapLayer(id, id, "", source, null, null));
	}

	/** The layer to draw over the map, or null while there is nothing to show. Any thread. */
	public static MapLayer layer() {
		return Pantograph.config().bteGermany.show ? shown.layer() : null;
	}

	static List<Region> all() {
		return shown.regions();
	}

	static Region byId(String id) {
		return shown.regions().stream().filter(region -> region.id().equals(id)).findFirst().orElse(null);
	}

	/**
	 * The region at a spot, the smallest if there are several, or null.
	 *
	 * @param tolerance how far next to a region smaller than that still hits it, in Web Mercator (0..1 across the world)
	 */
	static Region at(GeoPos pos, double tolerance) {
		double x = MapView.mercatorX(pos.lon());
		double y = MapView.mercatorY(pos.lat());
		Region best = null;
		double bestSize = Double.MAX_VALUE;
		for (Region region : layer() == null ? List.<Region>of() : shown.regions()) {
			double[] bounds = region.bounds();
			double size = Math.max(bounds[2] - bounds[0], bounds[3] - bounds[1]);
			boolean tiny = size < tolerance && Math.abs((bounds[0] + bounds[2]) / 2 - x) < tolerance && Math.abs((bounds[1] + bounds[3]) / 2 - y) < tolerance;
			if (size < bestSize && (tiny || region.contains(pos))) {
				best = region;
				bestSize = size;
			}
		}
		return best;
	}

	/**
	 * The corner of another region close to a spot, so neighbours can share it; or the spot itself.
	 *
	 * @param tolerance in Web Mercator
	 * @param except    the region being changed, or null
	 */
	static GeoPos snapped(GeoPos pos, double tolerance, Region except) {
		double x = MapView.mercatorX(pos.lon());
		double y = MapView.mercatorY(pos.lat());
		GeoPos best = pos;
		double bestDistance = tolerance;
		for (Region region : layer() == null ? List.<Region>of() : shown.regions()) {
			double[] bounds = region.bounds();
			if (except != null && region.id().equals(except.id()) || x < bounds[0] - tolerance || y < bounds[1] - tolerance
					|| x > bounds[2] + tolerance || y > bounds[3] + tolerance) {
				continue;
			}
			for (int i = 0; i < region.polygon().size(); i++) {
				double distance = Math.hypot(region.outline()[2 * i] - x, region.outline()[2 * i + 1] - y);
				if (distance < bestDistance) {
					bestDistance = distance;
					best = region.polygon().get(i);
				}
			}
		}
		return best;
	}

	/** How many there are, or why there are none; for the sidebar. */
	static Component status() {
		if (!settings().show) {
			return null;
		}
		if (failure != null) {
			return error(failure);
		}
		return loaded ? Component.translatable("pantograph.bteg.count", shown.regions().size()) : Component.translatable("pantograph.bteg.loading");
	}

	/** For the debug screen. */
	public static String describe() {
		return "regions " + (failure != null ? failure.code() + " (" + failure.getMessage() + ")" : loaded ? Integer.toString(shown.regions().size()) : "not loaded")
				+ ", " + (loggedIn() ? "logged in" + (username() == null ? "" : " as " + username()) : "not logged in");
	}

	// The login

	static boolean loggedIn() {
		return account != null && account.loggedIn();
	}

	static boolean loggingIn() {
		return account != null && account.loggingIn();
	}

	/** Name of the player at the website, or null if unknown. */
	static String username() {
		return profile == null ? null : profile.username();
	}

	/** Why the player can't create regions, or null if they can. */
	static Component createUnavailableReason() {
		if (!loggedIn()) {
			return Component.translatable("pantograph.bteg.needs_login");
		}
		return profile != null && !profile.canCreate() ? Component.translatable("pantograph.bteg.error.minecraft_not_linked") : null;
	}

	/** Has the player log in in their browser. */
	public static void login() {
		Selections.info(Component.translatable("pantograph.bteg.login.waiting"));
		answer(account.login(uri -> Minecraft.getInstance().execute(() -> MapActions.browser.accept(uri))),
				unused -> loadProfile(true), problem -> Selections.message(error(problem), true));
	}

	static void cancelLogin() {
		account.cancelLogin();
	}

	public static void logout() {
		account.logout();
		profile = null;
		Selections.info(Component.translatable("pantograph.bteg.login.logged_out"));
	}

	/** @param greet tell the player who they are */
	private static void loadProfile(boolean greet) {
		profileLoading = true;
		answer(asPlayer(api::me), loadedProfile -> {
			profileLoading = false;
			profile = loadedProfile;
			if (!greet) {
				return;
			}
			if (profile.canCreate()) {
				Selections.info(profile.username() == null ? Component.translatable("pantograph.bteg.login.done")
						: Component.translatable("pantograph.bteg.login.done_as", profile.username()));
			} else {
				Selections.message(Component.translatable("pantograph.bteg.error.minecraft_not_linked"), true);
			}
		}, problem -> {
			// Asked again when the regions are.
			profileLoading = false;
			profile = null;
			if (greet) {
				Selections.message(error(problem), true);
			} else {
				failure = failure == null ? problem : failure;
			}
		});
	}

	/** Runs a request with the player's token; once more with a new one if the website doesn't accept it (anymore). */
	private static <T> CompletableFuture<T> asPlayer(Function<String, CompletableFuture<T>> request) {
		Account player = account;
		return player.accessToken().thenCompose(token -> request.apply(token).exceptionallyCompose(error -> {
			MapApi.Failure problem = MapApi.Failure.of(error);
			if (!problem.code().equals("INVALID_TOKEN")) {
				return CompletableFuture.failedFuture(problem);
			}
			player.refused(token);
			return player.accessToken().thenCompose(request);
		}));
	}

	// Reading and changing one

	static void details(String id, Consumer<RegionDetails> onLoaded, Consumer<MapApi.Failure> onFailed) {
		MapApi website = api;
		CompletableFuture<RegionDetails> request = !loggedIn() ? website.details(id, null)
				: asPlayer(token -> website.details(id, token)).exceptionallyCompose(error -> MapApi.Failure.of(error).code().equals(Account.LOGIN_REQUIRED)
						? website.details(id, null) : CompletableFuture.failedFuture(error)); // the login has expired
		answer(request, details -> {
			replace(id, details.region());
			onLoaded.accept(details);
		}, onFailed);
	}

	static void create(List<GeoPos> polygon, boolean force, Consumer<RegionDetails> onSaved, Consumer<MapApi.Failure> onFailed) {
		MapApi website = api;
		answer(asPlayer(token -> website.create(polygon, force, token)), details -> {
			replace(details.region().id(), details.region());
			onSaved.accept(details);
		}, onFailed);
	}

	/** @param changes as {@link MapApi#change} takes them */
	static void change(String id, JsonObject changes, Consumer<RegionDetails> onSaved, Consumer<MapApi.Failure> onFailed) {
		MapApi website = api;
		answer(asPlayer(token -> website.change(id, changes, token)), details -> {
			replace(id, details.region());
			onSaved.accept(details);
		}, onFailed);
	}

	static void delete(String id, Runnable onDeleted, Consumer<MapApi.Failure> onFailed) {
		MapApi website = api;
		answer(asPlayer(token -> website.delete(id, token)), unused -> {
			replace(id, null);
			onDeleted.run();
		}, onFailed);
	}

	/** Shows a region as it is now (null: not anymore), without waiting for the next load. */
	private static void replace(String id, Region now) {
		Region before = byId(id);
		if (now == null ? before == null : same(before, now)) {
			return;
		}
		List<Region> regions = new ArrayList<>(shown.regions());
		regions.removeIf(region -> region.id().equals(id));
		if (now != null) {
			regions.add(now);
		}
		show(List.copyOf(regions));
		// The last answer isn't what is shown anymore.
		etag = null;
	}

	private static boolean same(Region a, Region b) {
		return a != null && a.status().equals(b.status()) && a.polygon().equals(b.polygon()) && java.util.Objects.equals(a.city(), b.city());
	}

	// Helpers

	/** Takes an answer on the render thread, unless another website was configured meanwhile. */
	private static <T> void answer(CompletableFuture<T> request, Consumer<T> onAnswer, Consumer<MapApi.Failure> onFailed) {
		int asked = generation;
		request.whenComplete((result, error) -> Minecraft.getInstance().execute(() -> {
			if (asked != generation) {
				return;
			}
			if (error != null) {
				onFailed.accept(MapApi.Failure.of(error));
			} else {
				onAnswer.accept(result);
			}
		}));
	}

	static Component error(MapApi.Failure problem) {
		String code = KNOWN_ERRORS.contains(problem.code()) ? problem.code() : "INTERNAL";
		return Component.translatable("pantograph.bteg.error." + code.toLowerCase(java.util.Locale.ROOT));
	}

	/** The website, or a region there. */
	static URI page(String regionId) {
		return URI.create(settings().url + (regionId == null ? "/" : "/?region=" + regionId));
	}
}
