package com.alpsbte.pantograph.bteg;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.alpsbte.pantograph.projection.GeoPos;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.net.http.HttpClient;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(30)
class WorldApiTest {

	private static final String VIENNA = "[\"16.37, 48.2\", \"16.38, 48.2\", \"16.38, 48.21\", \"16.37, 48.2\"]";
	private static final WorldApi.Player PLAYER = new WorldApi.Player(FakeBuildTheEarth.PLAYER, List.of());

	private final HttpClient http = HttpClient.newHttpClient();
	private FakeBuildTheEarth website;
	private WorldApi api;

	@BeforeEach
	void start() throws IOException {
		this.website = new FakeBuildTheEarth();
		this.api = new WorldApi(this.website.url, this.http, "test");
	}

	@AfterEach
	void stop() {
		this.website.close();
		this.http.shutdownNow();
	}

	private static String failure(CompletableFuture<?> request) {
		return MapApi.Failure.of(assertThrows(CompletionException.class, request::join)).code();
	}

	@Test
	void listsWhatIsOutsideOfGermany() {
		String vienna = this.website.add(FakeBuildTheEarth.SOMEONE, "Vienna", true, VIENNA);
		this.website.add(FakeBuildTheEarth.SOMEONE, "Berlin", true, "[\"13.40, 52.52\", \"13.41, 52.52\", \"13.41, 52.51\"]");
		// Broken ones don't take the others with them.
		String properties = "\"properties\": {\"id\": \"x\", \"finished\": true}}";
		this.website.broken.add("{\"geometry\": {\"type\": \"Polygon\", \"coordinates\": [[[1, 2], [null, 3], [4, 5]]]}, " + properties);
		this.website.broken.add("{\"geometry\": {\"type\": \"Polygon\", \"coordinates\": [[[1, 2], [2, 3]]]}, " + properties);
		this.website.broken.add("{\"geometry\": {\"type\": \"Polygon\", \"coordinates\": [[[1, 2], [2, 200], [4, 5]]]}, " + properties);
		this.website.broken.add("{\"geometry\": {\"type\": \"Polygon\", \"coordinates\": [[[-179, 2], [179, 2], [179, 5]]]}, " + properties);
		this.website.broken.add("{\"geometry\": null, " + properties);

		MapApi.Listing listing = this.api.regions(null).join();
		assertEquals(1, listing.regions().size());
		Region region = listing.regions().byId(vienna);
		assertTrue(region.world());
		assertEquals("finished", region.status());
		assertEquals(List.of(new GeoPos(48.2, 16.37), new GeoPos(48.2, 16.38), new GeoPos(48.21, 16.38)), region.polygon());
		assertNull(this.api.regions(listing.etag()).join().regions(), "unchanged");
	}

	@Test
	void knowsWhereGermanyEnds() {
		assertFalse(WorldApi.abroad(new GeoPos(52.52, 13.40)), "Berlin");
		assertFalse(WorldApi.abroad(new GeoPos(54.18, 7.89)), "Heligoland");
		assertTrue(WorldApi.abroad(new GeoPos(47.80, 13.04)), "Salzburg");
		assertTrue(WorldApi.abroad(new GeoPos(48.5734, 7.7521)), "Strasbourg");
		assertTrue(WorldApi.abroad(new GeoPos(-33.86, 151.21)), "Sydney");
	}

	@Test
	void readsDetails() {
		RegionDetails details = this.api.details(this.website.add(FakeBuildTheEarth.SOMEONE, "Dom", false, VIENNA)).join();
		assertEquals("Dom", details.region().city());
		assertEquals("BTE Vienna", details.team());
		assertEquals("someone", details.creator());
		assertEquals(List.of("helper", "Steve"), details.builders());
		assertEquals(4321, details.area());
		assertEquals(FakeBuildTheEarth.SOMEONE, details.ownerId());
		assertEquals("NOT_FOUND", failure(this.api.details("33333333-3333-4333-8333-333333333333")));
	}

	@Test
	void createsForATeamOfThePlayers() {
		WorldApi.Player player = this.api.player(FakeBuildTheEarth.TOKEN).join();
		assertEquals(FakeBuildTheEarth.PLAYER, player.id());
		assertEquals(List.of("BTE Vienna", "BTE Alps"), player.teams().stream().map(WorldApi.Team::name).toList(), "not those that don't let builders");
		assertEquals(WorldApi.LOGIN_EXPIRED, failure(this.api.player("old")));

		List<GeoPos> outline = List.of(new GeoPos(48.2, 0.00001), new GeoPos(48.3, 0.1), new GeoPos(48.3, 0.05));
		RegionDetails created = this.api.create(outline, player.teams().get(1), FakeBuildTheEarth.TOKEN).join();
		assertEquals("BTE Alps", created.team());
		assertEquals(outline, created.region().polygon());
		JsonObject claim = this.website.claims.get(created.region().id());
		assertEquals("[\"0.000010, 48.2\",\"0.1, 48.3\",\"0.05, 48.3\",\"0.000010, 48.2\"]", claim.get("area").toString());
		assertEquals(1, this.api.regions(null).join().regions().size(), "active, so it is on the map");
		assertEquals(WorldApi.TEAM_REFUSED, failure(this.api.create(outline, new WorldApi.Team("team-closed", ""), FakeBuildTheEarth.TOKEN)));
	}

	@Test
	void changesKeepTheRest() {
		String id = this.website.add(FakeBuildTheEarth.PLAYER, "Dom", false, VIENNA);
		JsonObject finished = new JsonObject();
		finished.addProperty("finished", true);
		RegionDetails changed = this.api.change(id, finished, PLAYER, FakeBuildTheEarth.TOKEN).join();
		assertTrue(changed.region().finished());
		assertEquals("Dom", changed.region().city());
		assertEquals(3, changed.region().polygon().size());

		List<GeoPos> outline = List.of(new GeoPos(48.2, 16.3), new GeoPos(48.3, 16.4), new GeoPos(48.3, 16.3), new GeoPos(48.2, 16.2));
		JsonObject moved = new JsonObject();
		moved.add("polygon", MapApi.polygon(outline));
		moved.addProperty("force", false);
		changed = this.api.change(id, moved, PLAYER, FakeBuildTheEarth.TOKEN).join();
		assertEquals(outline, changed.region().polygon());
		assertTrue(changed.region().finished());
		assertFalse(this.website.claims.get(id).has("force"));

		this.api.delete(id, PLAYER, FakeBuildTheEarth.TOKEN).join();
		assertTrue(this.website.claims.isEmpty());
	}

	@Test
	void neverTouchesOthersRegions() {
		String id = this.website.add(FakeBuildTheEarth.SOMEONE, "Dom", false, VIENNA);
		JsonObject finished = new JsonObject();
		finished.addProperty("finished", true);
		assertEquals("FORBIDDEN", failure(this.api.change(id, finished, PLAYER, FakeBuildTheEarth.TOKEN)));
		assertEquals("FORBIDDEN", failure(this.api.delete(id, PLAYER, FakeBuildTheEarth.TOKEN)));
		assertEquals(List.of("GET /claims/" + id, "GET /claims/" + id), this.website.requests);
	}
}
