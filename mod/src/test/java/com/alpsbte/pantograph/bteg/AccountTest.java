package com.alpsbte.pantograph.bteg;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.alpsbte.pantograph.projection.GeoPos;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(30)
class AccountTest {

	@TempDir
	Path folder;
	private final HttpClient http = HttpClient.newHttpClient();
	private FakeWebsite website;
	private MapApi api;

	@BeforeEach
	void start() throws IOException {
		this.website = new FakeWebsite();
		this.website.add("default", false, "Fulda", "[[50.55,9.67],[50.55,9.68],[50.56,9.68]]");
		this.api = new MapApi(this.website.url, this.http, "test");
	}

	@AfterEach
	void stop() {
		this.website.close();
		this.http.shutdownNow();
	}

	private Path sessionFile() {
		return this.folder.resolve("sub/session.json");
	}

	private Account account(String url) {
		return new Account(new Account.Settings(url, "", "", this.sessionFile(), "test", "done", "failed"), this.http);
	}

	private Account loggedIn() {
		Account account = this.account(this.website.url);
		account.login(null, this.website::browse).join();
		return account;
	}

	private static String failure(CompletableFuture<?> request) {
		return MapApi.Failure.of(assertThrows(CompletionException.class, request::join)).code();
	}

	@Test
	void logsInAndStaysLoggedIn() {
		Account account = this.account(this.website.url);
		assertFalse(account.loggedIn());
		assertEquals(Account.LOGIN_REQUIRED, failure(account.accessToken()));
		account.login(null, this.website::browse).join();
		assertTrue(account.loggedIn());
		assertFalse(account.loggingIn());
		assertEquals("access-1", account.accessToken().join());
		assertEquals("access-1", account.accessToken().join(), "still good");
		assertEquals("Builder", this.api.me("access-1").join().username());

		// After a restart: with the refresh token, once.
		Account later = this.account(this.website.url);
		assertTrue(later.loggedIn());
		CompletableFuture<String> one = later.accessToken();
		CompletableFuture<String> two = later.accessToken();
		assertEquals("access-2", one.join());
		assertEquals("access-2", two.join());
	}

	@Test
	void asksForTheRightThings() {
		CompletableFuture<URI> page = new CompletableFuture<>();
		Account account = this.account(this.website.url);
		CompletableFuture<Void> login = account.login(null, page::complete);
		URI uri = page.join();
		assertTrue(account.loggingIn());
		Map<String, String> query = FakeWebsite.query(uri.getRawQuery());
		assertEquals("code", query.get("response_type"));
		assertEquals("pantograph", query.get("client_id"));
		assertEquals("S256", query.get("code_challenge_method"));
		assertTrue(query.get("redirect_uri").matches("http://127\\.0\\.0\\.1:\\d+/callback"));
		// Someone else guessing the port gets nowhere.
		assertEquals(404, FakeWebsite.get(URI.create(query.get("redirect_uri") + "?state=wrong&code=evil")));
		assertFalse(login.isDone());
		account.cancelLogin();
		assertEquals(Account.LOGIN_CANCELLED, failure(login));
		assertFalse(account.loggedIn());
	}

	@Test
	void endsWhenKeycloakSaysSo() throws IOException {
		Account account = this.loggedIn();
		assertTrue(Files.exists(this.sessionFile()));
		account.refused("access-1");
		this.website.refreshToken = "another";
		assertEquals(Account.LOGIN_REQUIRED, failure(account.accessToken()));
		assertFalse(account.loggedIn());
		assertFalse(Files.exists(this.sessionFile()));
	}

	@Test
	void logsOut() throws InterruptedException {
		Account account = this.loggedIn();
		account.logout();
		assertFalse(account.loggedIn());
		assertFalse(Files.exists(this.sessionFile()));
		for (int i = 0; i < 100 && this.website.refreshToken != null; i++) {
			TimeUnit.MILLISECONDS.sleep(50);
		}
		assertNull(this.website.refreshToken, "revoked");
	}

	@Test
	void keepsTheLoginToItsWebsite() {
		this.loggedIn();
		assertFalse(this.account("https://map.example.org").loggedIn());
		assertTrue(this.account(this.website.url).loggedIn());
	}

	@Test
	void tellsSecretsOnlyToSafeServers() {
		assertTrue(MapApi.isSafe(URI.create("https://map.example.org/x")));
		assertTrue(MapApi.isSafe(URI.create("http://127.0.0.1:3000")));
		assertFalse(MapApi.isSafe(URI.create("http://map.example.org")));
		assertFalse(MapApi.isSafe(URI.create("http://127.0.0.1.example.org")));
		assertFalse(MapApi.isSafe(URI.create("http://localhost@example.org")));
	}

	@Test
	void readsAndChangesRegions() {
		MapApi.Listing listing = this.api.regions(null).join();
		Region region = listing.regions().all().iterator().next();
		assertEquals("Fulda", region.city());
		assertEquals("in_progress", region.status());
		assertEquals(new GeoPos(50.55, 9.67), region.polygon().getFirst());
		assertNull(this.api.regions(listing.etag()).join().regions(), "unchanged");

		assertFalse(this.api.details(region.id(), null).join().canEdit());
		assertEquals("INVALID_TOKEN", failure(this.api.details(region.id(), "old")));
		String token = this.loggedIn().accessToken().join();
		RegionDetails details = this.api.details(region.id(), token).join();
		assertTrue(details.canEdit());
		assertNull(details.address());
		assertNull(details.description());

		List<GeoPos> outline = List.of(new GeoPos(51, 9), new GeoPos(51, 9.1), new GeoPos(51.1, 9.1));
		this.website.trialPlot = true;
		assertEquals("TRIAL_PLOT_CONFLICT", failure(this.api.create(outline, false, token)));
		assertEquals(outline, this.api.create(outline, true, token).join().region().polygon());
		this.api.delete(region.id(), token).join();
		assertTrue(this.website.requests.contains("DELETE /api/mod/regions/" + region.id()));
	}

	@Test
	void explainsWhatIsWrongWithTheWebsite() {
		assertEquals(MapApi.UNSUPPORTED, failure(new MapApi(this.website.url + "/old", this.http, "test").regions(null)));
		String url = this.website.url;
		this.website.close();
		assertEquals(MapApi.UNREACHABLE, failure(new MapApi(url, this.http, "test").regions(null)));
	}

	@Test
	void handsOutTheTokenOfAnIdentityProvider() {
		Account account = this.loggedIn();
		assertEquals("world-token", account.providerToken("buildtheearth").join());
		assertTrue(this.website.requests.contains("GET /realms/test/broker/buildtheearth/token"));
		this.website.brokerAnswer(400, "User is not associated with identity provider");
		assertEquals(Account.PROVIDER_NOT_LINKED, failure(account.providerToken("buildtheearth")));
		this.website.brokerAnswer(403, "Client not authorized to retrieve tokens from identity provider");
		assertEquals(Account.PROVIDER_NOT_ALLOWED, failure(account.providerToken("buildtheearth")));
		this.website.brokerAnswer(502, "Unable to refresh token");
		assertEquals(WorldApi.LOGIN_EXPIRED, failure(account.providerToken("buildtheearth")));
		assertTrue(account.loggedIn(), "still, to BTE Germany");
		account.logout();
		assertEquals(Account.LOGIN_REQUIRED, failure(account.providerToken("buildtheearth")));
	}

	@Test
	void logsInWithAGivenProvider() {
		CompletableFuture<URI> page = new CompletableFuture<>();
		Account account = this.account(this.website.url);
		account.login("buildtheearth", page::complete);
		Map<String, String> query = FakeWebsite.query(page.join().getRawQuery());
		assertEquals("buildtheearth", query.get("kc_idp_hint"));
		assertEquals("login", query.get("prompt"));
		account.cancelLogin();
		assertEquals(this.website.url + "/realms/test/account/account-security/linked-accounts", account.linkedAccountsPage().join().toString());
	}
}
