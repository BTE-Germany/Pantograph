package com.alpsbte.pantograph.bteg;

import com.alpsbte.pantograph.commands.Ui;
import com.alpsbte.pantograph.map.MapActions;
import com.alpsbte.pantograph.projection.GeoPos;
import com.alpsbte.pantograph.server.Selections;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.InputConstants;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/** What the website knows about the selected region, and what can be done with it. Under the map's toolbar. GUI units. */
final class RegionPanel {

	static final int PREFERRED_WIDTH = 230;
	/** As long as the website lets them be. */
	private static final int MAX_DESCRIPTION = 500;
	private static final int MAX_DESCRIPTION_LINES = 6;
	private static final int PADDING = 6;
	private static final int HEADER = 20;
	private static final int BUTTON_HEIGHT = 16;
	private static final int GAP = 4;
	private static final long DELETE_CONFIRM_MILLIS = 3_000;

	/** A clickable area of the last frame. {@code label} is null for the close button. */
	private record Hit(Component label, int left, int top, int width, int height, Runnable action) {}

	private record Button(Component label, Component disabledReason, boolean primary, Runnable action) {}

	/** Id of the region shown, or null. Kept between openings of the map. */
	private static String selected = null;

	private final Font font;
	private final Consumer<GeoPos> teleport;
	private final EditBox descriptionField;
	private final List<Hit> hits = new ArrayList<>();
	private RegionDetails details;
	private MapApi.Failure failure;
	/** Which region the details were asked for, and whether as a logged-in player. */
	private String asked;
	private boolean askedLoggedIn;
	private boolean busy;
	private boolean describing;
	private long deleteUntil;
	private int[] bounds = {0, 0, 0, 0};
	private Component tooltip;

	/** @param teleport takes the player to a spot */
	RegionPanel(Font font, Consumer<GeoPos> teleport) {
		this.font = font;
		this.teleport = teleport;
		this.descriptionField = new EditBox(font, 0, 0, 100, BUTTON_HEIGHT, Component.empty());
		this.descriptionField.setMaxLength(MAX_DESCRIPTION);
		this.descriptionField.setHint(Component.translatable("pantograph.bteg.description_hint").withStyle(ChatFormatting.DARK_GRAY));
	}

	static boolean isOpen() {
		return selected != null;
	}

	static String selected() {
		return selected;
	}

	static void close() {
		selected = null;
	}

	void open(String id) {
		selected = id;
		this.asked = null;
	}

	/** Shows a region just saved, without asking for it again. */
	void open(RegionDetails saved) {
		selected = saved.region().id();
		this.expect(selected);
		this.details = saved;
	}

	private void expect(String id) {
		this.asked = id;
		this.askedLoggedIn = Regions.loggedIn();
		this.details = null;
		this.failure = null;
		this.busy = false;
		this.stopDescribing();
		this.deleteUntil = 0;
	}

	private void load() {
		String id = selected;
		this.expect(id);
		Regions.details(id, loaded -> {
			if (id.equals(this.asked)) {
				this.details = loaded;
			}
		}, problem -> {
			if (id.equals(this.asked)) {
				this.failure = problem;
			}
		});
	}

	// Drawing

	void extract(GuiGraphicsExtractor graphics, int x, int y, int width, int maxHeight, int mouseX, int mouseY, float partialTick) {
		// Also after a login: the player may be allowed more now.
		if (!selected.equals(this.asked) || this.askedLoggedIn != Regions.loggedIn() && !this.busy) {
			this.load();
		}
		if (this.details != null && this.details.region().world()) {
			Regions.wantWorldPlayer();
		}
		this.hits.clear();
		this.tooltip = null;
		Region region = this.details != null ? this.details.region() : Regions.byId(selected);

		int inner = width - 2 * PADDING;
		List<FormattedCharSequence> lines = new ArrayList<>();
		for (Component line : this.lines()) {
			lines.addAll(this.font.split(line, inner));
		}
		List<Button> buttons = this.buttons(region);
		List<List<Button>> rows = this.rows(buttons, inner);
		int fieldHeight = this.describing ? BUTTON_HEIGHT + GAP : 0;
		int below = fieldHeight + rows.size() * (BUTTON_HEIGHT + GAP) - GAP + PADDING;
		int room = Math.max(1, (maxHeight - HEADER - PADDING - GAP - below) / this.font.lineHeight);
		if (lines.size() > room) {
			lines = lines.subList(0, room);
		}
		int height = HEADER + PADDING + lines.size() * this.font.lineHeight + GAP + below;
		this.bounds = new int[] {x, y, width, height};

		graphics.fill(x, y, x + width, y + height, Ui.BACKGROUND);
		graphics.outline(x, y, width, height, Ui.BORDER);
		graphics.fill(x + 1, y + 1, x + width - 1, y + HEADER - 1, Ui.HEADER);
		graphics.fill(x + 1, y + HEADER - 1, x + width - 1, y + HEADER, Ui.SEPARATOR);
		if (region != null) {
			graphics.fill(x + PADDING, y + 7, x + PADDING + 6, y + 13, 0xFF000000 | region.rgb());
			String title = Ui.fit(this.font, title(region).getString(), width - PADDING - 10 - HEADER);
			graphics.text(this.font, title, x + PADDING + 10, y + (HEADER - this.font.lineHeight) / 2 + 1, Ui.TEXT, false);
		}
		int size = HEADER - 2;
		int closeLeft = x + width - 1 - size;
		boolean overClose = Ui.inside(mouseX, mouseY, closeLeft, y + 1, size, size);
		if (overClose) {
			graphics.fill(closeLeft, y + 1, closeLeft + size, y + 1 + size, Ui.HOVER);
		}
		Ui.glyphCentered(graphics, Ui.DELETE_GLYPH, closeLeft, y + 1, size, size, overClose ? Ui.TEXT : Ui.TEXT_DIM);
		this.hits.add(new Hit(null, closeLeft, y + 1, size, size, RegionPanel::close));

		int top = y + HEADER + PADDING;
		for (FormattedCharSequence line : lines) {
			graphics.text(this.font, line, x + PADDING, top, Ui.TEXT_SOFT, false);
			top += this.font.lineHeight;
		}
		top += GAP;
		if (this.describing) {
			this.descriptionField.setX(x + PADDING);
			this.descriptionField.setY(top);
			this.descriptionField.setWidth(inner);
			this.descriptionField.extractRenderState(graphics, mouseX, mouseY, partialTick);
			top += fieldHeight;
		}
		for (List<Button> row : rows) {
			int left = x + PADDING;
			for (Button button : row) {
				this.button(graphics, button, left, top, mouseX, mouseY);
				left += Ui.buttonWidth(this.font, button.label()) + GAP;
			}
			top += BUTTON_HEIGHT + GAP;
		}
		if (this.tooltip != null) {
			Ui.tooltip(graphics, this.font, this.tooltip, mouseX, mouseY);
		}
	}

	static Component title(Region region) {
		return region.city() == null ? Component.translatable("pantograph.bteg.region") : Component.literal(region.city());
	}

	static Component status(Region region) {
		return Component.translatable("pantograph.bteg.status." + region.status());
	}

	private List<Component> lines() {
		if (this.failure != null) {
			return List.of(Regions.error(this.failure));
		}
		if (this.details == null) {
			return List.of(Component.translatable("pantograph.bteg.loading"));
		}
		RegionDetails about = this.details;
		List<Component> lines = new ArrayList<>();
		lines.add(line("status", status(about.region())));
		if (about.team() != null) {
			lines.add(line("team", Component.literal(about.team())));
		}
		if (about.address() != null) {
			lines.add(line("address", Component.literal(about.address())));
		}
		if (about.state() != null) {
			lines.add(line("state", Component.literal(about.state())));
		}
		lines.add(line("area", Component.literal(RegionEditor.area(about.area()))));
		if (about.buildings() > 0) {
			lines.add(line("buildings", Component.literal(Integer.toString(about.buildings()))));
		}
		if (about.creator() != null) {
			lines.add(line("creator", Component.literal(about.creator())));
		}
		if (!about.builders().isEmpty()) {
			lines.add(line("builders", Component.literal(String.join(", ", about.builders()))));
		}
		String description = plain(about.description());
		if (!description.isEmpty() && !this.describing) {
			List<String> shown = description.lines().limit(MAX_DESCRIPTION_LINES).toList();
			shown.forEach(text -> lines.add(Component.literal(text).withStyle(ChatFormatting.GRAY)));
		}
		return lines;
	}

	private static Component line(String key, Component value) {
		return Component.translatable("pantograph.bteg.info." + key).append(": ").withStyle(ChatFormatting.GRAY)
				.append(value.copy().withStyle(ChatFormatting.WHITE));
	}

	/** A description without the website's formatting. */
	private static String plain(String description) {
		if (description == null) {
			return "";
		}
		return description.replaceAll("(?i)<br\\s*/?>|</p>|</li>", "\n").replaceAll("<[^>]*>", "").replace("&nbsp;", " ").replace("&lt;", "<")
				.replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&").strip();
	}

	/** Whether the one-line text field can change the description without losing anything of it. */
	private static boolean simple(String description) {
		return description == null || plain(description).equals(description.strip()) && !description.contains("\n");
	}

	private List<Button> buttons(Region region) {
		List<Button> buttons = new ArrayList<>();
		if (this.describing) {
			Component wait = this.busy ? Component.translatable("pantograph.bteg.edit.saving") : null;
			buttons.add(new Button(Component.translatable("pantograph.bteg.edit.save"), wait, true, this::saveDescription));
			buttons.add(new Button(Component.translatable("pantograph.bteg.edit.cancel"), wait, false, this::stopDescribing));
			return buttons;
		}
		if (region != null) {
			GeoPos spot = region.spot();
			buttons.add(new Button(Component.translatable("pantograph.bteg.teleport"), MapActions.teleportUnavailableReason(Minecraft.getInstance(), spot),
					false, () -> this.teleport.accept(spot)));
		}
		String id = selected;
		buttons.add(new Button(Component.translatable("pantograph.bteg.website"), null, false, () -> MapActions.browser.accept(Regions.page(id))));
		if (this.failure != null) {
			buttons.add(new Button(Component.translatable("pantograph.bteg.retry"), null, true, this::load));
			return buttons;
		}
		if (this.details == null) {
			return buttons;
		}
		if (!Regions.loggedIn()) {
			buttons.add(new Button(Component.translatable("pantograph.bteg.login_to_edit"),
					Regions.loggingIn() ? Component.translatable("pantograph.bteg.login.waiting") : null, true, Regions::login));
			return buttons;
		}
		if (this.details.region().world() && Regions.canConnectWorld()) {
			buttons.add(new Button(Component.translatable("pantograph.bteg.world.connect"),
					Regions.loggingIn() ? Component.translatable("pantograph.bteg.login.waiting") : null, true, Regions::connectWorld));
		}
		if (!Regions.mayEdit(this.details)) {
			return buttons;
		}
		Component wait = this.busy ? Component.translatable("pantograph.bteg.edit.saving") : null;
		RegionDetails about = this.details;
		buttons.add(new Button(Component.translatable("pantograph.bteg.edit_outline"), wait, true, () -> {
			RegionEditor.start(RegionDraft.of(about.region()));
			close();
		}));
		if (about.region().type().equals("default")) {
			boolean finished = about.region().finished();
			buttons.add(new Button(Component.translatable(finished ? "pantograph.bteg.reopen" : "pantograph.bteg.finish"), wait, false, () -> {
				JsonObject changes = new JsonObject();
				changes.addProperty("finished", !finished);
				this.change(changes);
			}));
		}
		buttons.add(new Button(Component.translatable("pantograph.bteg.describe"),
				wait != null ? wait : simple(about.description()) ? null : Component.translatable("pantograph.bteg.describe_on_website"), false, this::describe));
		boolean armed = System.currentTimeMillis() < this.deleteUntil;
		buttons.add(new Button(Component.translatable(armed ? "pantograph.bteg.delete_confirm" : "pantograph.bteg.delete"), wait, false, this::delete));
		return buttons;
	}

	private List<List<Button>> rows(List<Button> buttons, int width) {
		List<List<Button>> rows = new ArrayList<>();
		int left = width;
		for (Button button : buttons) {
			int needed = Ui.buttonWidth(this.font, button.label()) + GAP;
			if (rows.isEmpty() || left + needed - GAP > width) {
				rows.add(new ArrayList<>());
				left = 0;
			}
			rows.getLast().add(button);
			left += needed;
		}
		return rows;
	}

	private void button(GuiGraphicsExtractor graphics, Button button, int left, int top, int mouseX, int mouseY) {
		int width = Ui.buttonWidth(this.font, button.label());
		boolean hovered = Ui.inside(mouseX, mouseY, left, top, width, BUTTON_HEIGHT);
		boolean enabled = button.disabledReason() == null;
		Ui.button(graphics, this.font, button.label(), left, top, width, BUTTON_HEIGHT, hovered, enabled, button.primary());
		if (enabled) {
			this.hits.add(new Hit(button.label(), left, top, width, BUTTON_HEIGHT, button.action()));
		} else if (hovered) {
			this.tooltip = button.disabledReason();
		}
	}

	/** The middle of a button that can be used, by its label's translation key; null if there is none. */
	double[] button(String key) {
		for (Hit hit : this.hits) {
			if (Ui.isText(hit.label(), key)) {
				return new double[] {hit.left() + hit.width() / 2.0, hit.top() + hit.height() / 2.0};
			}
		}
		return null;
	}

	boolean contains(double mouseX, double mouseY) {
		return isOpen() && Ui.inside(mouseX, mouseY, this.bounds[0], this.bounds[1], this.bounds[2], this.bounds[3]);
	}

	/** Where it was last drawn: {x, y, width, height}. */
	int[] bounds() {
		return this.bounds;
	}

	// Changing the region

	private void change(JsonObject changes) {
		String id = this.asked;
		this.busy = true;
		Regions.change(id, changes, changed -> {
			Selections.info(Component.translatable("pantograph.bteg.saved"));
			if (id.equals(this.asked)) {
				this.busy = false;
				this.details = changed;
				this.stopDescribing();
			}
		}, problem -> this.failed(id, problem));
	}

	private void failed(String id, MapApi.Failure problem) {
		Selections.message(Regions.error(problem), true);
		if (id.equals(this.asked)) {
			this.busy = false;
		}
	}

	private void delete() {
		long now = System.currentTimeMillis();
		if (now >= this.deleteUntil) {
			this.deleteUntil = now + DELETE_CONFIRM_MILLIS;
			return;
		}
		this.deleteUntil = 0;
		String id = this.asked;
		this.busy = true;
		Regions.delete(id, () -> {
			Selections.info(Component.translatable("pantograph.bteg.deleted"));
			if (id.equals(selected)) {
				close();
			}
		}, problem -> this.failed(id, problem));
	}

	private void describe() {
		this.describing = true;
		this.descriptionField.setValue(this.details.description() == null ? "" : this.details.description());
		this.descriptionField.setFocused(true);
	}

	private void stopDescribing() {
		this.describing = false;
		this.descriptionField.setFocused(false);
	}

	private void saveDescription() {
		if (!this.busy) {
			JsonObject changes = new JsonObject();
			changes.addProperty("description", this.descriptionField.getValue().strip());
			this.change(changes);
		}
	}

	// Input

	/** @return whether the click was inside the panel (it is then used up) */
	boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		if (!this.contains(event.x(), event.y())) {
			return false;
		}
		if (event.button() != InputConstants.MOUSE_BUTTON_LEFT) {
			return true;
		}
		if (this.describing && Ui.inside(event.x(), event.y(), this.descriptionField.getX(), this.descriptionField.getY(),
				this.descriptionField.getWidth(), this.descriptionField.getHeight())) {
			this.descriptionField.mouseClicked(event, doubleClick);
			return true;
		}
		for (Hit hit : List.copyOf(this.hits)) {
			if (Ui.inside(event.x(), event.y(), hit.left(), hit.top(), hit.width(), hit.height())) {
				hit.action().run();
				return true;
			}
		}
		return true;
	}

	boolean keyPressed(KeyEvent event) {
		if (event.key() == InputConstants.KEY_ESCAPE) {
			if (this.describing) {
				this.stopDescribing();
			} else {
				close();
			}
			return true;
		}
		if (!this.describing) {
			return false;
		}
		if (event.key() == InputConstants.KEY_RETURN || event.key() == InputConstants.KEY_NUMPADENTER) {
			this.saveDescription();
		} else {
			this.descriptionField.keyPressed(event);
		}
		// Everything else is typing, not map controls.
		return true;
	}

	boolean charTyped(CharacterEvent event) {
		if (!this.describing) {
			return false;
		}
		this.descriptionField.charTyped(event);
		return true;
	}
}
