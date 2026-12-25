package com.alpsbte.pantograph.gametest;

import com.alpsbte.pantograph.Pantograph;
import com.alpsbte.pantograph.browser.BrowserBridge;
import com.alpsbte.pantograph.bteg.FakeBuildTheEarth;
import com.alpsbte.pantograph.bteg.FakeWebsite;
import com.alpsbte.pantograph.bteg.RegionControls;
import com.alpsbte.pantograph.bteg.Regions;
import com.alpsbte.pantograph.config.PantographConfig;
import com.alpsbte.pantograph.location.ProjectionContext;
import com.alpsbte.pantograph.map.DebugScreen;
import com.alpsbte.pantograph.map.MapActions;
import com.alpsbte.pantograph.map.MapScreen;
import com.alpsbte.pantograph.projection.GeoPos;
import com.alpsbte.pantograph.protocol.Message;
import com.alpsbte.pantograph.selection.WorldEditSelection;
import com.alpsbte.pantograph.server.Selections;
import com.alpsbte.pantograph.server.ServerChannel;
import com.alpsbte.pantograph.tiles.MapLayers;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.Blaze3D;
import com.mojang.blaze3d.platform.InputConstants;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import net.buildtheearth.terracore.geo.projection.OutOfProjectionBoundsException;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.input.KeyEvent;

/**
 * BTE Germany's regions, with a stand-in for its website and Keycloak: shown on the map, the minimap and the map in the browser;
 * logging in; drawing one, changing it, creating one from a WorldEdit selection and deleting it; and the debug settings.
 */
public final class RegionsGameTest implements FabricClientGameTest {

	private static final GeoPos FRANKFURT = new GeoPos(50.1106, 8.6820);

	private double scale;

	@Override
	public void runTest(ClientGameTestContext context) {
		TestKeys.freeMapKey(context);
		FakePlugin.install();
		try (FakeWebsite website = new FakeWebsite(); FakeBuildTheEarth world = new FakeBuildTheEarth()) {
			Path session = Files.createTempDirectory("pantograph-test").resolve("session.json");
			website.add("default", true, "Frankfurt am Main", "[[50.1112,8.6800],[50.1112,8.6812],[50.1107,8.6812],[50.1107,8.6800]]");
			website.add("default", false, "Frankfurt am Main", "[[50.1105,8.6803],[50.1105,8.6811],[50.1101,8.6811]]");
			website.add("plot", false, null, "[[50.1112,8.6826],[50.1112,8.6832],[50.1109,8.6832],[50.1109,8.6826]]");
			website.add("event", false, "Berlin", "[[52.52,13.40],[52.52,13.41],[52.51,13.41]]");
			String someones = world.add(FakeBuildTheEarth.SOMEONE, "Stephansdom", true, "[\"16.3730, 48.2090\", \"16.3742, 48.2090\", \"16.3742, 48.2084\", \"16.3730, 48.2084\"]");
			String players = world.add(FakeBuildTheEarth.PLAYER, "Graben", false, "[\"16.3700, 48.2090\", \"16.3712, 48.2090\", \"16.3712, 48.2084\", \"16.3700, 48.2084\"]");
			context.runOnClient(client -> {
				Pantograph.selectLayer(Pantograph.layers().get(MapLayers.BTEG_DARK));
				Pantograph.config().bteGermany = new PantographConfig.BteGermany();
				Pantograph.config().bteGermany.url = website.url;
				Pantograph.config().bteGermany.worldUrl = world.url;
				Pantograph.config().grid.show = false;
				Pantograph.config().minimap = new PantographConfig.Minimap();
				Regions.configure(Pantograph.config().bteGermany, session);
				// Like a real browser, not on the game's thread.
				MapActions.browser = uri -> Thread.ofVirtual().start(() -> website.browse(uri));
			});
			try (TestSingleplayerContext singleplayer = context.worldBuilder().create()) {
				singleplayer.getConnection().waitForChunksRender();
				context.waitFor(client -> ServerChannel.serverPlugin() != null, 100);
				singleplayer.getServer().runCommand("gamemode creative @a");
				double[] xz = context.computeOnClient(client -> blockAt(FRANKFURT));
				singleplayer.getServer().runCommand(String.format(Locale.ROOT, "tp @a %.2f ~ %.2f 45 0", xz[0], xz[1]));
				context.waitTicks(40);
				this.scale = context.computeOnClient(client -> (double) client.getWindow().getGuiScale());
				context.waitFor(client -> Regions.layer() != null, 20 * 20);
				this.waitForTiles(context);
				context.takeScreenshot("pantograph-regions-minimap");

				this.show(context, website);
				this.logIn(context, website);
				String id = this.draw(context, website);
				this.change(context, website, id);
				this.fromSelection(context, website);
				this.inTheBrowser(context);
				this.outsideOfGermany(context, singleplayer, website, world, someones, players);
				this.debugScreen(context, website);
				context.getInput().pressKey(InputConstants.KEY_ESCAPE);
				context.waitForScreen(null);
			}
		} catch (IOException e) {
			throw new AssertionError(e);
		} finally {
			FakePlugin.uninstall();
			context.runOnClient(client -> {
				MapActions.browser = Blaze3D::openUri;
				Pantograph.config().bteGermany = new PantographConfig.BteGermany();
				Pantograph.config().bteGermany.show = false;
				Pantograph.saveConfig();
				Pantograph.reloadConfig(client);
			});
		}
	}

	private void show(ClientGameTestContext context, FakeWebsite website) {
		context.getInput().setCursorPos(300, 300);
		context.getInput().pressKey(InputConstants.KEY_N);
		context.waitForScreen(MapScreen.class);
		this.waitForTiles(context);
		this.hover(context, new GeoPos(50.1104, 8.6809));
		context.takeScreenshot("pantograph-regions");
		// A click selects it; without a login there is nothing to change.
		this.click(context, new GeoPos(50.1104, 8.6809));
		this.waitForButton(context, "pantograph.bteg.login_to_edit");
		context.takeScreenshot("pantograph-regions-panel-logged-out");
		expect(website.requests.stream().filter(request -> request.equals("GET /api/mod/regions")).count() == 1, "the list is asked for once: " + website.requests);
	}

	private void logIn(ClientGameTestContext context, FakeWebsite website) {
		context.clickScreenButton("pantograph.map.regions");
		context.waitTicks(3);
		context.takeScreenshot("pantograph-regions-menu");
		this.clickEntry(context, "pantograph.bteg.menu.login");
		context.waitFor(client -> website.refreshToken != null, 20 * 20);
		// The open panel asks again: now it may be changed.
		this.waitForButton(context, "pantograph.bteg.edit_outline");
		context.takeScreenshot("pantograph-regions-logged-in");
		context.getInput().pressKey(InputConstants.KEY_ESCAPE);
		context.waitTicks(2);
	}

	/** Draws a square, moves one of its corners, takes that back, and saves it. */
	private String draw(ClientGameTestContext context, FakeWebsite website) {
		context.clickScreenButton("pantograph.map.regions");
		context.waitTicks(3);
		this.clickEntry(context, "pantograph.bteg.menu.draw");
		GeoPos[] corners = {new GeoPos(50.1100, 8.6820), new GeoPos(50.1100, 8.6828), new GeoPos(50.1104, 8.6828), new GeoPos(50.1104, 8.6820)};
		for (int i = 0; i < corners.length; i++) {
			this.click(context, corners[i]);
			int count = i + 1;
			expect(context.computeOnClient(client -> RegionControls.draft().size()) == count, "corner " + count);
		}
		this.hover(context, new GeoPos(50.1102, 8.6816));
		context.takeScreenshot("pantograph-regions-drawing");
		this.click(context, corners[0]);
		this.waitForButton(context, "pantograph.bteg.edit.save");

		// Into a bow tie: that can't be saved.
		this.drag(context, corners[1], new GeoPos(50.1107, 8.6824));
		context.waitTicks(3);
		context.takeScreenshot("pantograph-regions-crossing");
		expect(context.computeOnClient(client -> regions(client).button("pantograph.bteg.edit.save")) == null, "a crossing outline can't be saved");
		// Not Ctrl+Z: where Z is depends on the keyboard layout.
		context.getInput().pressKey(InputConstants.KEY_BACKSPACE);
		context.waitTicks(2);

		int before = website.regions.size();
		website.trialPlot = true;
		context.getInput().pressKey(InputConstants.KEY_RETURN);
		this.waitForButton(context, "pantograph.bteg.edit.save_anyway");
		context.takeScreenshot("pantograph-regions-trial-plot");
		expect(website.regions.size() == before, "not saved without asking");
		this.press(context, "pantograph.bteg.edit.save_anyway");
		this.waitForButton(context, "pantograph.bteg.edit_outline");
		website.trialPlot = false;
		expect(website.regions.size() == before + 1, "the new region is saved");
		this.waitForTiles(context);
		context.takeScreenshot("pantograph-regions-created");
		JsonObject created = website.regions.values().stream().filter(region -> region.get("city").toString().equals("\"Neustadt\"")).findFirst().orElseThrow();
		expect(created.getAsJsonArray("polygon").size() == 4 && Math.abs(created.getAsJsonArray("polygon").get(1).getAsJsonArray().get(1).getAsDouble()
				- corners[1].lon()) < 5e-5, "its outline: " + created);
		return created.get("id").getAsString();
	}

	private void change(ClientGameTestContext context, FakeWebsite website, String id) {
		this.press(context, "pantograph.bteg.finish");
		this.waitForButton(context, "pantograph.bteg.reopen");
		expect(website.regions.get(id).get("finished").getAsBoolean(), "finished");

		this.press(context, "pantograph.bteg.describe");
		context.getInput().typeChars("Hallo n");
		this.press(context, "pantograph.bteg.edit.save");
		this.waitForButton(context, "pantograph.bteg.describe");
		expect(website.regions.get(id).get("description").getAsString().equals("Hallo n"), "the description, and the map still open");
		context.takeScreenshot("pantograph-regions-changed");

		// A new corner from the middle of an edge; edges only have a handle there when they are long enough on screen.
		context.clickScreenButton("pantograph.map.zoom_in");
		context.waitTicks(20);
		this.press(context, "pantograph.bteg.edit_outline");
		context.waitTicks(2);
		// The map up a bit, from under the bar.
		this.drag(context, new GeoPos(50.1112, 8.6824), new GeoPos(50.1118, 8.6824));
		this.drag(context, new GeoPos(50.1102, 8.6828), new GeoPos(50.1102, 8.6833));
		expect(context.computeOnClient(client -> RegionControls.draft().size()) == 5, "a fifth corner");
		context.waitTicks(2);
		context.takeScreenshot("pantograph-regions-editing");
		context.getInput().pressKey(InputConstants.KEY_RETURN);
		this.waitForButton(context, "pantograph.bteg.delete");
		expect(website.regions.get(id).getAsJsonArray("polygon").size() == 5, "the new outline");

		// Leaving with changes takes two presses.
		this.press(context, "pantograph.bteg.edit_outline");
		context.waitTicks(2);
		this.drag(context, new GeoPos(50.1102, 8.6833), new GeoPos(50.1102, 8.6830));
		context.getInput().pressKey(InputConstants.KEY_ESCAPE);
		context.waitTicks(2);
		expect(!context.computeOnClient(client -> RegionControls.draft()).isEmpty(), "asked before discarding");
		context.getInput().pressKey(InputConstants.KEY_ESCAPE);
		context.waitTicks(2);
		expect(context.computeOnClient(client -> RegionControls.draft()).isEmpty(), "discarded");

		this.click(context, new GeoPos(50.1102, 8.6824));
		this.press(context, "pantograph.bteg.delete");
		context.waitTicks(2);
		expect(website.regions.containsKey(id), "asked before deleting");
		this.press(context, "pantograph.bteg.delete_confirm");
		context.waitFor(client -> !website.regions.containsKey(id), 100);
		context.waitTicks(5);
	}

	private void fromSelection(ClientGameTestContext context, FakeWebsite website) {
		context.runOnClient(client -> {
			int[] from = MapActions.blockAt(new GeoPos(50.1104, 8.6816));
			int[] to = MapActions.blockAt(new GeoPos(50.1100, 8.6824));
			Selections.request(Message.SelectPosition.PRIMARY, from[0], from[1]);
			Selections.request(Message.SelectPosition.SECONDARY, to[0], to[1]);
		});
		context.waitFor(client -> WorldEditSelection.placed() != null && WorldEditSelection.placed().closed(), 100);
		int before = website.regions.size();
		context.clickScreenButton("pantograph.map.regions");
		context.waitTicks(3);
		this.clickEntry(context, "pantograph.bteg.menu.from_selection");
		context.waitTicks(3);
		expect(context.computeOnClient(client -> RegionControls.draft().size()) == 4, "a cuboid has four corners");
		this.waitForTiles(context);
		context.takeScreenshot("pantograph-regions-from-selection");
		this.press(context, "pantograph.bteg.edit.save");
		this.waitForButton(context, "pantograph.bteg.edit_outline");
		expect(website.regions.size() == before + 1, "saved");
	}

	/** The regions of buildtheearth.net: looking at someone's, changing and deleting the player's own, and creating one for a build team. */
	private void outsideOfGermany(ClientGameTestContext context, TestSingleplayerContext singleplayer, FakeWebsite website, FakeBuildTheEarth world,
			String someones, String players) {
		context.getInput().pressKey(InputConstants.KEY_ESCAPE);
		context.runOnClient(client -> client.gui.setScreen(null));
		website.brokerAnswer(400, "User is not associated with identity provider");
		double[] xz = context.computeOnClient(client -> blockAt(new GeoPos(48.2082, 16.3721)));
		singleplayer.getServer().runCommand(String.format(Locale.ROOT, "tp @a %.2f ~ %.2f 45 0", xz[0], xz[1]));
		context.waitTicks(40);
		context.getInput().setCursorPos(300, 300);
		context.runOnClient(Pantograph::openMap);
		context.waitForScreen(MapScreen.class);
		this.waitForTiles(context);
		expect(world.requests.equals(java.util.List.of("GET /claims/geojson")), "asked for the list once, and not yet as the player: " + world.requests);

		// Not connected yet.
		this.click(context, new GeoPos(48.2087, 16.3706));
		this.waitForButton(context, "pantograph.bteg.world.connect");
		expect(context.computeOnClient(client -> regions(client).button("pantograph.bteg.edit_outline")) == null, "nothing to change yet");
		context.takeScreenshot("pantograph-world-not-connected");
		website.brokerAnswer(502, "Unable to refresh token");
		context.runOnClient(client -> Regions.logout());
		website.brokerAnswer(200, null);
		this.press(context, "pantograph.bteg.login_to_edit");
		this.waitForButton(context, "pantograph.bteg.edit_outline");
		context.takeScreenshot("pantograph-world-own");
		this.press(context, "pantograph.bteg.finish");
		this.waitForButton(context, "pantograph.bteg.reopen");
		expect(world.claims.get(players).get("finished").getAsBoolean() && world.claims.get(players).get("name").getAsString().equals("Graben"), "finished, with its name");

		this.click(context, new GeoPos(48.2087, 16.3736));
		this.waitForButton(context, "pantograph.bteg.website");
		context.waitTicks(20);
		context.takeScreenshot("pantograph-world-someones");
		expect(context.computeOnClient(client -> regions(client).button("pantograph.bteg.edit_outline")) == null
				&& context.computeOnClient(client -> regions(client).button("pantograph.bteg.delete")) == null, "only one's own can be changed");
		context.getInput().pressKey(InputConstants.KEY_ESCAPE);
		context.waitTicks(2);

		context.clickScreenButton("pantograph.map.regions");
		context.waitTicks(3);
		this.clickEntry(context, "pantograph.bteg.menu.draw");
		this.click(context, new GeoPos(48.2080, 16.3716));
		this.click(context, new GeoPos(48.2080, 16.3726));
		this.click(context, new GeoPos(48.2083, 16.3726));
		context.getInput().pressKey(InputConstants.KEY_RETURN);
		this.press(context, "pantograph.bteg.world.team");
		context.takeScreenshot("pantograph-world-create");
		int before = website.regions.size();
		this.press(context, "pantograph.bteg.edit.save");
		this.waitForButton(context, "pantograph.bteg.delete");
		expect(world.claims.size() == 3 && website.regions.size() == before, "created at buildtheearth.net only");
		expect(world.claims.values().stream().anyMatch(claim -> claim.get("team").getAsString().equals("team-alps")), "for the second team");
		this.waitForTiles(context);
		context.takeScreenshot("pantograph-world-created");
		this.press(context, "pantograph.bteg.delete");
		this.press(context, "pantograph.bteg.delete_confirm");
		context.waitFor(client -> world.claims.size() == 2, 100);
		expect(world.claims.containsKey(someones) && world.claims.containsKey(players), "the others are still there");
	}

	private void inTheBrowser(ClientGameTestContext context) {
		int port = context.computeOnClient(client -> BrowserBridge.start(0));
		String origin = "http://127.0.0.1:" + port;
		JsonObject state = JsonParser.parseString(new String(get(context, origin, "/v1/map/state").body())).getAsJsonObject();
		String layer = state.getAsJsonObject("regions").get("id").getAsString();
		HttpResponse<byte[]> tile = get(context, origin, "/v1/map/tiles/" + layer + "/14/8587/5548");
		expect(tile.statusCode() == 200 && tile.body()[1] == 'P', "a tile with regions: " + tile.statusCode());
		expect(get(context, origin, "/v1/map/tiles/" + layer + "/14/0/0").statusCode() == 422, "a tile without regions");
		expect(get(context, origin, "/v1/map/tiles/bteg-regions-0/14/8587/5548").statusCode() == 404, "a tile of an old version");
		context.runOnClient(client -> BrowserBridge.configure(Pantograph.config().browser));
	}

	private static HttpResponse<byte[]> get(ClientGameTestContext context, String origin, String path) {
		var answer = HttpClient.newHttpClient().sendAsync(HttpRequest.newBuilder(URI.create(origin + path)).header("X-Pantograph", "1").build(),
				HttpResponse.BodyHandlers.ofByteArray());
		context.waitFor(client -> answer.isDone(), 20 * 15);
		return answer.join();
	}

	private void debugScreen(ClientGameTestContext context, FakeWebsite website) {
		// Ctrl+Shift+D, straight to the screen: the test's keys come without modifiers.
		context.runOnClient(client -> client.gui.screen().keyPressed(
				new KeyEvent(InputConstants.KEY_D, 'd', InputConstants.MOD_CONTROL | InputConstants.MOD_SHIFT)));
		context.waitForScreen(DebugScreen.class);
		context.waitTicks(2);
		context.takeScreenshot("pantograph-debug");
		context.runOnClient(client -> {
			DebugScreen screen = (DebugScreen) client.gui.screen();
			expect(screen.field("Map website (API)").getValue().equals(website.url), "the website in use");
			screen.field("Map website (API)").setValue("not a website");
			screen.field("Refresh regions (s)").setValue("60");
		});
		context.waitTicks(2);
		context.takeScreenshot("pantograph-debug-invalid");
		context.clickScreenButton("Save");
		expect(context.computeOnClient(client -> Pantograph.config().bteGermany.refreshSeconds) == 120, "nothing invalid is saved");
		context.runOnClient(client -> ((DebugScreen) client.gui.screen()).field("Map website (API)").setValue(website.url + "/"));
		context.clickScreenButton("Save");
		context.waitTicks(2);
		expect(context.computeOnClient(client -> Pantograph.config().bteGermany.refreshSeconds) == 60
				&& context.computeOnClient(client -> Pantograph.config().bteGermany.url).equals(website.url), "saved, without the slash");
		context.clickScreenButton("Close");
		context.waitForScreen(MapScreen.class);
		context.waitFor(client -> Regions.layer() != null, 20 * 20);
	}

	// Helpers

	private static double[] blockAt(GeoPos pos) {
		try {
			return ProjectionContext.projection().fromGeo(pos);
		} catch (OutOfProjectionBoundsException e) {
			throw new AssertionError(e);
		}
	}

	private static RegionControls regions(net.minecraft.client.Minecraft client) {
		return ((MapScreen) client.gui.screen()).regions();
	}

	private void hover(ClientGameTestContext context, GeoPos pos) {
		double[] at = context.computeOnClient(client -> ((MapScreen) client.gui.screen()).guiPositionOf(pos));
		context.getInput().setCursorPos(at[0] * this.scale, at[1] * this.scale);
		context.waitTicks(2);
	}

	private void click(ClientGameTestContext context, GeoPos pos) {
		this.hover(context, pos);
		context.getInput().pressMouse(InputConstants.MOUSE_BUTTON_LEFT);
		// Not a double click with the next one.
		context.waitTicks(8);
	}

	private void drag(ClientGameTestContext context, GeoPos from, GeoPos to) {
		this.hover(context, from);
		context.getInput().holdMouse(InputConstants.MOUSE_BUTTON_LEFT);
		context.waitTick();
		this.hover(context, to);
		context.getInput().releaseMouse(InputConstants.MOUSE_BUTTON_LEFT);
		context.waitTicks(8);
	}

	private void clickEntry(ClientGameTestContext context, String key) {
		double[] at = context.computeOnClient(client -> ((MapScreen) client.gui.screen()).contextMenuEntry(key));
		this.clickAt(context, at);
	}

	private void press(ClientGameTestContext context, String key) {
		this.waitForButton(context, key);
		this.clickAt(context, context.computeOnClient(client -> regions(client).button(key)));
	}

	private void clickAt(ClientGameTestContext context, double[] at) {
		context.getInput().setCursorPos(at[0] * this.scale, at[1] * this.scale);
		context.waitTicks(2);
		context.getInput().pressMouse(InputConstants.MOUSE_BUTTON_LEFT);
		context.waitTicks(8);
	}

	private void waitForButton(ClientGameTestContext context, String key) {
		context.waitFor(client -> regions(client).button(key) != null, 20 * 15);
	}

	private void waitForTiles(ClientGameTestContext context) {
		context.waitTicks(5);
		context.waitFor(client -> {
			var tiles = Pantograph.tilesIfLoaded();
			var regions = Regions.layer() == null ? null : Pantograph.tiles(Regions.layer());
			return tiles != null && tiles.loadedCount() > 0 && tiles.queuedDownloads() == 0 && (regions == null || regions.queuedDownloads() == 0);
		}, 20 * 60);
		context.waitTicks(15);
	}

	private static void expect(boolean condition, String what) {
		if (!condition) {
			throw new AssertionError("Expected " + what);
		}
	}
}
