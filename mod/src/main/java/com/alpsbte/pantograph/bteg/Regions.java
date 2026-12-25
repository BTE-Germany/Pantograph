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
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

/**
 * The regions of BTE Germany's map, those of buildtheearth.net outside of Germany, and the player's login. They are asked for
 * while something shows them, and again from time to time for others' changes. Render thread only, except {@link #layer}.
 */
public final class Regions {

	/** Id of the layer that shows them, followed by its revision. */
	public static final String LAYER_PREFIX = "bteg-regions-";
	private static final int MAX_ZOOM = 21;
	private static final long RETRY_MILLIS = 30_000;
	/** Those of buildtheearth.net are some megabytes. */
	private static final long WORLD_REFRESH_MILLIS = 15 * 60_000;
	/** Two outlines with bounds this close are the same, in Web Mercator (some centimetres). */
	private static final double SAME = 2e-9;
	private static final String WORLD_PAGE = "https://buildtheearth.net/map";
	/** The error codes there are texts for. */
	private static final Set<String> KNOWN_ERRORS = Set.of(MapApi.UNREACHABLE, MapApi.UNSUPPORTED, Account.LOGIN_REQUIRED, Account.LOGIN_CANCELLED,
			Account.LOGIN_TIMEOUT, Account.LOGIN_FAILED, "LOGIN_UNAVAILABLE", "INVALID_TOKEN", "INVALID_BODY", "INVALID_POLYGON", "SELF_INTERSECTING",
			"MINECRAFT_NOT_LINKED", "FORBIDDEN", "NOT_FOUND", "TRIAL_PLOT_CONFLICT", "INTERNAL",
			WorldApi.UNREACHABLE, WorldApi.LOGIN_EXPIRED, WorldApi.TEAM_REFUSED, WorldApi.BUSY, Account.PROVIDER_NOT_LINKED, Account.PROVIDER_NOT_ALLOWED);

	/** The regions as drawn: each change has a new revision, so tiles of the last one aren't mixed in. */
	private record Shown(int revision, RegionIndex own, RegionIndex world, MapLayer layer) {}

	/** One of the two lists, as last loaded. */
	private static final class Feed {
		private RegionIndex regions = RegionIndex.EMPTY;
		private String etag;
		private boolean loaded = false;
		private boolean loading = false;
		private long nextLoad = 0;
		/** Why the last try to load it failed, or null. */
		private MapApi.Failure failure;

		private void reload() {
			this.etag = null;
			this.nextLoad = 0;
			this.failure = null;
		}
	}

	private static volatile Shown shown = new Shown(0, RegionIndex.EMPTY, RegionIndex.EMPTY, null);
	private static HttpClient http;
	private static MapApi api;
	private static WorldApi worldApi;
	private static Account account;
	/** Counts the configurations, so late answers of the last website are dropped. */
	private static int generation = 0;
	/** BTE Germany's. */
	private static Feed own = new Feed();
	/** Those of buildtheearth.net. */
	private static Feed world = new Feed();
	private static MapApi.Profile profile;
	private static boolean profileLoading = false;
	/** The player at buildtheearth.net, once {@link #wantWorldPlayer asked for}. */
	private static WorldApi.Player worldPlayer;
	private static boolean worldPlayerLoading = false;
	private static long nextWorldPlayer = 0;
	/** Another one after each login and logout, so a late answer for the last player is dropped. */
	private static Object worldSession = new Object();
	/** Why the last try to get to know them failed, or null. */
	private static MapApi.Failure worldPlayerFailure;
	/** The one of their build teams to create regions for. */
	private static int team = 0;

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
		worldApi = new WorldApi(settings.worldUrl, http, Pantograph.userAgent());
		account = new Account(new Account.Settings(settings.url, settings.issuer, settings.clientId, sessionFile, Pantograph.userAgent(),
				Component.translatable("pantograph.bteg.login.page_done").getString(),
				Component.translatable("pantograph.bteg.login.page_failed").getString()), http);
		own = new Feed();
		world = new Feed();
		profile = null;
		profileLoading = false;
		forgetWorldPlayer();
		RegionEditor.stopWaiting();
		RegionPanel.close();
		show();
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
		if (profile == null && !profileLoading && own.failure == null && account.loggedIn()) {
			loadProfile(false);
		}
		load(own, api::regions, settings().refreshSeconds * 1000L);
		if (settings().world) {
			load(world, worldApi::regions, WORLD_REFRESH_MILLIS);
		}
	}

	private static void load(Feed feed, Function<String, CompletableFuture<MapApi.Listing>> request, long refreshMillis) {
		if (feed.loading || System.currentTimeMillis() < feed.nextLoad) {
			return;
		}
		feed.loading = true;
		answer(request.apply(feed.etag), listing -> {
			feed.loading = false;
			feed.loaded = true;
			feed.failure = null;
			feed.nextLoad = System.currentTimeMillis() + refreshMillis;
			feed.etag = listing.etag();
			if (listing.regions() != null) {
				feed.regions = listing.regions();
				show();
			}
		}, problem -> {
			feed.loading = false;
			if (feed.failure == null) {
				Pantograph.LOGGER.warn("Could not load the regions of {}: {} {}", feed == own ? "BTE Germany" : "buildtheearth.net", problem.code(),
						problem.getMessage());
			}
			feed.failure = problem;
			feed.nextLoad = System.currentTimeMillis() + RETRY_MILLIS;
		});
	}

	/** Loads them the next time they are drawn, changed or not. */
	public static void reload() {
		own.reload();
		world.reload();
	}

	/** They look different now. */
	static void redraw() {
		show();
	}

	private static void show() {
		int revision = shown.revision() + 1;
		if (shown.layer() != null) {
			Pantograph.closeTiles(shown.layer().id());
		}
		RegionIndex ours = own.regions;
		RegionIndex others = settings().world ? withoutOurs(world.regions, ours) : RegionIndex.EMPTY;
		if (ours.size() == 0 && others.size() == 0) {
			shown = new Shown(revision, ours, others, null);
			return;
		}
		String id = LAYER_PREFIX + revision;
		boolean fill = settings().fill;
		Function<TileKey, List<Region>> onTile = tile -> {
			List<Region> regions = others.near(tile, RegionTileMaker.MARGIN);
			regions.addAll(ours.near(tile, RegionTileMaker.MARGIN));
			return regions;
		};
		// Asked for every tile in every frame.
		Map<TileKey, Boolean> near = new ConcurrentHashMap<>();
		TileSource source = TileSource.of(new TileSource.Drawn((cache, client, agent) -> new RegionTileMaker(onTile, () -> fill),
				key -> near.computeIfAbsent(key, tile -> ours.anyNear(tile, RegionTileMaker.MARGIN) || others.anyNear(tile, RegionTileMaker.MARGIN))),
				id, MAX_ZOOM);
		shown = new Shown(revision, ours, others, new MapLayer(id, id, "", source, null, null));
	}

	/** BTE Germany's map passes its regions on to buildtheearth.net, also the few just across the border: those are here twice. */
	private static RegionIndex withoutOurs(RegionIndex others, RegionIndex ours) {
		List<Region> twice = new ArrayList<>();
		for (Region region : ours.all()) {
			double[] bounds = region.bounds();
			for (Region other : others.in(bounds[0], bounds[1], bounds[2], bounds[3])) {
				boolean same = true;
				for (int i = 0; i < bounds.length; i++) {
					same &= Math.abs(bounds[i] - other.bounds()[i]) < SAME;
				}
				if (same) {
					twice.add(other);
				}
			}
		}
		return others.without(twice);
	}

	/** The layer to draw over the map, or null while there is nothing to show. Any thread. */
	public static MapLayer layer() {
		return Pantograph.config().bteGermany.show ? shown.layer() : null;
	}

	static Region byId(String id) {
		Region region = shown.own().byId(id);
		return region != null ? region : shown.world().byId(id);
	}

	private static boolean isWorld(String id) {
		return own.regions.byId(id) == null && world.regions.byId(id) != null;
	}

	/** Those shown whose bounds are within {@code tolerance} of a spot, in Web Mercator. */
	private static List<Region> around(double x, double y, double tolerance) {
		if (layer() == null) {
			return List.of();
		}
		List<Region> regions = shown.own().in(x - tolerance, y - tolerance, x + tolerance, y + tolerance);
		regions.addAll(shown.world().in(x - tolerance, y - tolerance, x + tolerance, y + tolerance));
		return regions;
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
		for (Region region : around(x, y, tolerance)) {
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
		for (Region region : around(x, y, tolerance)) {
			if (except != null && region.id().equals(except.id())) {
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

	/** How many there are of BTE Germany, or why there are none; for the sidebar. */
	static Component status() {
		return settings().show ? status(own, "pantograph.bteg.count") : null;
	}

	/** The same for those outside of Germany. */
	static Component worldStatus() {
		return settings().show && settings().world ? status(world, "pantograph.bteg.world_count") : null;
	}

	private static Component status(Feed feed, String count) {
		if (feed.failure != null) {
			return error(feed.failure);
		}
		return feed.loaded ? Component.translatable(count, feed.regions.size()) : Component.translatable("pantograph.bteg.loading");
	}

	/** For the debug screen. */
	public static String describe() {
		return "regions " + describe(own) + ", world " + (settings().world ? describe(world) : "off") + ", " + (loggedIn() ? "logged in" + (username() == null ? "" : " as " + username()) : "not logged in");
	}

	private static String describe(Feed feed) {
		return feed.failure != null ? feed.failure.code() + " (" + feed.failure.getMessage() + ")" : feed.loaded ? Integer.toString(feed.regions.size()) : "not loaded";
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

	/** Why the player can't create regions at a spot (or anywhere, if that is null), or null if they can. */
	static Component createUnavailableReason(GeoPos where) {
		if (!loggedIn()) {
			return Component.translatable("pantograph.bteg.needs_login");
		}
		boolean ours = where == null ? !settings().world : !WorldApi.abroad(where);
		return ours && profile != null && !profile.canCreate() ? Component.translatable("pantograph.bteg.error.minecraft_not_linked") : null;
	}

	/** Has the player log in in their browser. */
	public static void login() {
		login(null);
	}

	private static void login(String provider) {
		Selections.info(Component.translatable("pantograph.bteg.login.waiting"));
		answer(account.login(provider, uri -> Minecraft.getInstance().execute(() -> MapActions.browser.accept(uri))),
				unused -> {
					forgetWorldPlayer();
					loadProfile(true);
				}, problem -> Selections.message(error(problem), true));
	}

	static void cancelLogin() {
		account.cancelLogin();
	}

	public static void logout() {
		account.logout();
		profile = null;
		forgetWorldPlayer();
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
				own.failure = own.failure == null ? problem : own.failure;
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

	// The player at buildtheearth.net

	private static void forgetWorldPlayer() {
		worldSession = new Object();
		worldPlayer = null;
		worldPlayerLoading = false;
		nextWorldPlayer = 0;
		worldPlayerFailure = null;
		team = 0;
	}

	/** Gets to know the player at buildtheearth.net, if they are logged in and it isn't known yet; for whatever depends on it. */
	static void wantWorldPlayer() {
		if (worldPlayer != null || worldPlayerLoading || !loggedIn() || System.currentTimeMillis() < nextWorldPlayer) {
			return;
		}
		worldPlayerLoading = true;
		Object session = worldSession;
		answer(worldToken().thenCompose(worldApi::player), loadedPlayer -> {
			if (session == worldSession) {
				worldPlayerLoading = false;
				worldPlayerFailure = null;
				worldPlayer = loadedPlayer;
			}
		}, problem -> {
			if (session != worldSession) {
				return;
			}
			if (worldPlayerFailure == null) {
				Pantograph.LOGGER.warn("Could not log in to buildtheearth.net: {} {}", problem.code(), problem.getMessage());
			}
			worldPlayerLoading = false;
			worldPlayerFailure = problem;
			nextWorldPlayer = System.currentTimeMillis() + RETRY_MILLIS;
		});
	}

	private static CompletableFuture<String> worldToken() {
		return account.providerToken(settings().worldProvider);
	}

	/** Whether the player can do something about not being logged in to buildtheearth.net: see {@link #connectWorld}. */
	static boolean canConnectWorld() {
		return loggedIn() && worldPlayerFailure != null
				&& (worldPlayerFailure.code().equals(Account.PROVIDER_NOT_LINKED) || worldPlayerFailure.code().equals(WorldApi.LOGIN_EXPIRED));
	}

	/** Has the player connect their account to buildtheearth.net, or log in there again. */
	static void connectWorld() {
		if (worldPlayerFailure != null && worldPlayerFailure.code().equals(Account.PROVIDER_NOT_LINKED)) {
			Selections.info(error(worldPlayerFailure));
			answer(account.linkedAccountsPage(), MapActions.browser, problem -> Selections.message(error(problem), true));
			nextWorldPlayer = 0;
		} else {
			login(settings().worldProvider);
		}
	}

	/** Why the player can't create regions outside of Germany, or null if they can. */
	static Component worldCreateUnavailableReason() {
		wantWorldPlayer();
		if (worldPlayer != null) {
			return worldPlayer.teams().isEmpty() ? Component.translatable("pantograph.bteg.world.no_team") : null;
		}
		return worldPlayerFailure != null ? error(worldPlayerFailure) : Component.translatable("pantograph.bteg.loading");
	}

	/** The build team the player creates regions for outside of Germany, or null while there is none. */
	static WorldApi.Team team() {
		return worldPlayer == null || worldPlayer.teams().isEmpty() ? null : worldPlayer.teams().get(team % worldPlayer.teams().size());
	}

	/** Takes the next of the player's build teams. */
	static void nextTeam() {
		team++;
	}

	/** Whether the player may change a region. */
	static boolean mayEdit(RegionDetails details) {
		if (!details.region().world()) {
			return details.canEdit();
		}
		return worldPlayer != null && worldPlayer.id().equals(details.ownerId());
	}

	// Reading and changing one

	static void details(String id, Consumer<RegionDetails> onLoaded, Consumer<MapApi.Failure> onFailed) {
		if (isWorld(id)) {
			answer(worldApi.details(id), details -> {
				replace(id, details.region());
				onLoaded.accept(details);
			}, onFailed);
			return;
		}
		MapApi website = api;
		CompletableFuture<RegionDetails> request = !loggedIn() ? website.details(id, null)
				: asPlayer(token -> website.details(id, token)).exceptionallyCompose(error -> MapApi.Failure.of(error).code().equals(Account.LOGIN_REQUIRED)
						? website.details(id, null) : CompletableFuture.failedFuture(error)); // the login has expired
		answer(request, details -> {
			replace(id, details.region());
			onLoaded.accept(details);
		}, onFailed);
	}

	/** Whether a new region with this outline belongs to buildtheearth.net. */
	static boolean abroad(List<GeoPos> polygon) {
		return WorldApi.abroad(Region.of("", "default", false, null, polygon).spot());
	}

	static void create(List<GeoPos> polygon, boolean force, Consumer<RegionDetails> onSaved, Consumer<MapApi.Failure> onFailed) {
		MapApi website = api;
		WorldApi worldWebsite = worldApi;
		WorldApi.Team forTeam = team();
		CompletableFuture<RegionDetails> request = !abroad(polygon) ? asPlayer(token -> website.create(polygon, force, token))
				: forTeam == null ? CompletableFuture.failedFuture(new MapApi.Failure(WorldApi.TEAM_REFUSED, "No build team"))
				: worldToken().thenCompose(token -> worldWebsite.create(polygon, forTeam, token));
		answer(request, details -> {
			replace(details.region().id(), details.region());
			onSaved.accept(details);
		}, onFailed);
	}

	/** @param changes as {@link MapApi#change} takes them */
	static void change(String id, JsonObject changes, Consumer<RegionDetails> onSaved, Consumer<MapApi.Failure> onFailed) {
		MapApi website = api;
		answer(isWorld(id) ? asWorldPlayer((player, token) -> worldApi.change(id, changes, player, token))
				: asPlayer(token -> website.change(id, changes, token)), details -> {
			replace(id, details.region());
			onSaved.accept(details);
		}, onFailed);
	}

	static void delete(String id, Runnable onDeleted, Consumer<MapApi.Failure> onFailed) {
		MapApi website = api;
		answer(isWorld(id) ? asWorldPlayer((player, token) -> worldApi.delete(id, player, token))
				: asPlayer(token -> website.delete(id, token)), unused -> {
			replace(id, null);
			onDeleted.run();
		}, onFailed);
	}

	private static <T> CompletableFuture<T> asWorldPlayer(BiFunction<WorldApi.Player, String, CompletableFuture<T>> request) {
		WorldApi.Player player = worldPlayer;
		return player == null ? CompletableFuture.failedFuture(new MapApi.Failure("FORBIDDEN", "Not logged in to buildtheearth.net"))
				: worldToken().thenCompose(token -> request.apply(player, token));
	}

	/** Shows a region as it is now (null: not anymore), without waiting for the next load. */
	private static void replace(String id, Region now) {
		Feed feed = now != null && now.world() || isWorld(id) ? world : own;
		Region before = feed.regions.byId(id);
		if (now == null ? before == null : same(before, now)) {
			return;
		}
		feed.regions = feed.regions.with(id, now);
		// The last answer isn't what is shown anymore.
		feed.etag = null;
		show();
	}

	private static boolean same(Region a, Region b) {
		return a != null && a.status().equals(b.status()) && a.polygon().equals(b.polygon())
				// Only the details of those have it.
				&& (a.world() || java.util.Objects.equals(a.city(), b.city()));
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

	/** The website, or a region there; for one of buildtheearth.net that one's. */
	static URI page(String regionId) {
		if (regionId != null && isWorld(regionId)) {
			return URI.create(WORLD_PAGE + "?claim=" + regionId);
		}
		return URI.create(settings().url + (regionId == null ? "/" : "/?region=" + regionId));
	}
}
