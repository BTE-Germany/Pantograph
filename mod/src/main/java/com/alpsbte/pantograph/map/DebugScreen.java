package com.alpsbte.pantograph.map;

import com.alpsbte.pantograph.Pantograph;
import com.alpsbte.pantograph.bteg.Regions;
import com.alpsbte.pantograph.commands.Ui;
import com.alpsbte.pantograph.config.PantographConfig;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Predicate;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * Settings for developers and for testing: which servers the mod talks to, and what it keeps. Not mentioned anywhere in
 * the game: Ctrl+Shift+D on the map opens it. In English only, like the game's own debug screen.
 */
public final class DebugScreen extends Screen {

	/**
	 * One value of the config.
	 *
	 * @param hint  what an empty field means, or an example
	 * @param valid whether the text can be saved
	 */
	private record Setting(String label, String hint, Function<PantographConfig, String> get, BiConsumer<PantographConfig, String> set,
			Predicate<String> valid) {}

	private static final List<Setting> SETTINGS = List.of(
			new Setting("Map website (API)", PantographConfig.BteGermany.DEFAULT_URL, config -> config.bteGermany.url,
					(config, value) -> config.bteGermany.url = value, DebugScreen::isAddress),
			new Setting("Keycloak realm", "from the website", config -> config.bteGermany.issuer,
					(config, value) -> config.bteGermany.issuer = value, value -> value.isEmpty() || isAddress(value)),
			new Setting("Keycloak client", "from the website", config -> config.bteGermany.clientId,
					(config, value) -> config.bteGermany.clientId = value, value -> !value.contains(" ")),
			number("Refresh regions (s)", PantographConfig.BteGermany.MIN_REFRESH_SECONDS, 3600, config -> config.bteGermany.refreshSeconds,
					(config, value) -> config.bteGermany.refreshSeconds = value),
			new Setting("BuildTheEarth API", PantographConfig.BteGermany.DEFAULT_WORLD_URL, config -> config.bteGermany.worldUrl,
					(config, value) -> config.bteGermany.worldUrl = value, DebugScreen::isAddress),
			new Setting("BuildTheEarth login", PantographConfig.BteGermany.DEFAULT_WORLD_PROVIDER, config -> config.bteGermany.worldProvider,
					(config, value) -> config.bteGermany.worldProvider = value, value -> value.matches("[A-Za-z0-9_-]+")),
			new Setting("Vector tile server", PantographConfig.VectorMaps.DEFAULT_SERVER, config -> config.vectorMaps.server,
					(config, value) -> config.vectorMaps.server = value, DebugScreen::isAddress),
			number("Browser map port", 1024, 65535, config -> config.browser.port, (config, value) -> config.browser.port = value),
			number("Downloads at once", 1, 8, config -> config.downloads.maxConcurrentDownloads,
					(config, value) -> config.downloads.maxConcurrentDownloads = value));

	private static final int ROW = 16;
	private static final int FIELD_HEIGHT = 14;
	private static final int BUTTON_HEIGHT = 18;
	private static final int LABEL_WIDTH = 110;
	private static final int TOP = 22;
	private static final int INVALID = 0xFFFF6060;

	private final List<EditBox> fields = new ArrayList<>();
	private Button saveButton;
	/** What the last button did. */
	private String message = "";

	public DebugScreen() {
		super(Component.literal("Pantograph debug settings"));
	}

	private static Setting number(String label, int min, int max, Function<PantographConfig, Integer> get, BiConsumer<PantographConfig, Integer> set) {
		return new Setting(label, min + "-" + max, config -> Integer.toString(get.apply(config)), (config, value) -> set.accept(config, Integer.parseInt(value)),
				value -> value.matches("\\d{1,5}") && Integer.parseInt(value) >= min && Integer.parseInt(value) <= max);
	}

	private static boolean isAddress(String value) {
		return !value.isEmpty() && PantographConfig.webAddress(value, null) != null;
	}

	private int left() {
		return Math.max(6, this.width / 2 - 190);
	}

	private int contentWidth() {
		return this.width - 2 * this.left();
	}

	@Override
	protected void init() {
		// What was typed survives a resize.
		List<String> typed = this.fields.stream().map(EditBox::getValue).toList();
		this.fields.clear();
		for (int i = 0; i < SETTINGS.size(); i++) {
			Setting setting = SETTINGS.get(i);
			EditBox field = new EditBox(this.font, this.left() + LABEL_WIDTH, TOP + i * ROW, this.contentWidth() - LABEL_WIDTH, FIELD_HEIGHT,
					Component.literal(setting.label()));
			field.setMaxLength(300);
			field.setHint(Component.literal(setting.hint()).withColor(0x707070));
			field.setValue(typed.isEmpty() ? setting.get().apply(Pantograph.config()) : typed.get(i));
			field.setResponder(value -> this.check());
			this.fields.add(this.addRenderableWidget(field));
		}
		int top = TOP + SETTINGS.size() * ROW + 4;
		this.saveButton = this.button("Save", 0, 3, top, this::save);
		this.button("Defaults", 1, 3, top, () -> this.fill(new PantographConfig(), "Defaults filled in, not saved yet"));
		this.button("Close", 2, 3, top, this::onClose);
		top += BUTTON_HEIGHT + 4;
		this.button("Reload regions", 0, 3, top, () -> {
			Regions.reload();
			this.message = "Regions are loaded again";
		});
		this.button("Clear map cache", 1, 3, top, () -> {
			Pantograph.clearTileCache();
			this.message = "Cached map tiles deleted";
		});
		this.button("Log out", 2, 3, top, () -> {
			Regions.logout();
			this.message = "Logged out";
		});
		this.check();
	}

	private Button button(String label, int column, int columns, int top, Runnable action) {
		int width = (this.contentWidth() - (columns - 1) * 4) / columns;
		return this.addRenderableWidget(Button.builder(Component.literal(label), button -> action.run())
				.bounds(this.left() + column * (width + 4), top, width, BUTTON_HEIGHT).build());
	}

	private void fill(PantographConfig config, String done) {
		for (int i = 0; i < SETTINGS.size(); i++) {
			this.fields.get(i).setValue(SETTINGS.get(i).get().apply(config));
		}
		this.message = done;
	}

	private void check() {
		boolean valid = true;
		for (int i = 0; i < this.fields.size(); i++) {
			EditBox field = this.fields.get(i);
			boolean ok = SETTINGS.get(i).valid().test(field.getValue().strip());
			field.setTextColor(ok ? Ui.TEXT_SOFT : INVALID);
			valid &= ok;
		}
		if (this.saveButton != null) {
			this.saveButton.active = valid;
		}
	}

	private void save() {
		if (!this.saveButton.active) {
			return;
		}
		for (int i = 0; i < SETTINGS.size(); i++) {
			SETTINGS.get(i).set().accept(Pantograph.config(), this.fields.get(i).getValue().strip());
		}
		Pantograph.saveConfig();
		// Everything that was set up with the old values is set up anew.
		Pantograph.reloadConfig(this.minecraft);
		this.fill(Pantograph.config(), "Saved");
	}

	@Override
	public void onClose() {
		Pantograph.openMap(this.minecraft);
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
		super.extractRenderState(graphics, mouseX, mouseY, partialTick);
		graphics.text(this.font, this.title, this.left(), 8, Ui.TEXT, false);
		String version = "Pantograph " + Pantograph.version();
		graphics.text(this.font, version, this.width - this.left() - this.font.width(version), 8, Ui.TEXT_DIM, false);
		for (int i = 0; i < SETTINGS.size(); i++) {
			graphics.text(this.font, SETTINGS.get(i).label(), this.left(), TOP + i * ROW + (FIELD_HEIGHT - this.font.lineHeight) / 2 + 1, Ui.TEXT_SOFT, false);
		}
		int top = TOP + SETTINGS.size() * ROW + 2 * (BUTTON_HEIGHT + 4) + 6;
		String state = String.format(Locale.ROOT, "Layer %s | %s", Pantograph.layer().id(), Regions.describe());
		graphics.text(this.font, Ui.fit(this.font, state, this.contentWidth()), this.left(), top, Ui.TEXT_DIM, false);
		graphics.text(this.font, this.message, this.left(), top + this.font.lineHeight + 2, Ui.WARNING, false);
	}

	/** For the game test: the text field of a setting. */
	public EditBox field(String label) {
		for (int i = 0; i < SETTINGS.size(); i++) {
			if (SETTINGS.get(i).label().equals(label)) {
				return this.fields.get(i);
			}
		}
		return null;
	}
}
