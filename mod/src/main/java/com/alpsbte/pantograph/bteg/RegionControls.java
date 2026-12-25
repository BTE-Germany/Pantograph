package com.alpsbte.pantograph.bteg;

import com.alpsbte.pantograph.commands.CommandPanel;
import com.alpsbte.pantograph.map.MapActions;
import com.alpsbte.pantograph.map.MapContextMenu;
import com.alpsbte.pantograph.map.MapView;
import com.alpsbte.pantograph.map.TileRenderer;
import com.alpsbte.pantograph.projection.GeoPos;
import com.alpsbte.pantograph.selection.SelectionOverlay;
import com.alpsbte.pantograph.selection.WorldEditSelection;
import com.alpsbte.pantograph.tiles.MapLayer;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

/** BTE Germany's regions on the map screen: showing them, selecting one, and drawing and changing them. */
public final class RegionControls {

	/** How far next to a tiny region a click still hits it, in GUI units. */
	private static final double HIT_DISTANCE = 4;
	/** Metres a corner of a WorldEdit selection has to stick out to be kept: its outline has points along its edges. */
	private static final double SELECTION_TOLERANCE = 0.4;

	private final MapView view;
	private final Consumer<GeoPos> lookAt;
	private final RegionEditor editor;
	private final RegionPanel panel;
	private Region hovered = null;

	/**
	 * @param lookAt   moves the map to a spot
	 * @param teleport takes the player to a spot
	 */
	public RegionControls(Font font, MapView view, Consumer<GeoPos> lookAt, Consumer<GeoPos> teleport) {
		this.view = view;
		this.lookAt = lookAt;
		this.panel = new RegionPanel(font, teleport);
		this.editor = new RegionEditor(font, this.panel::open);
	}

	/** Whether an outline is being drawn or changed: the map's clicks are for that then. */
	public boolean editing() {
		return RegionEditor.active();
	}

	private boolean panelShown() {
		return RegionPanel.isOpen() && !CommandPanel.isOpen() && !this.editing();
	}

	// Drawing

	/** Draws the regions over the map's layer. @param ratio view pixels per GUI unit */
	public static void drawLayer(GuiGraphicsExtractor graphics, double ratio, MapView view, float originX, float originY) {
		Regions.refresh();
		MapLayer layer = Regions.layer();
		if (layer != null) {
			TileRenderer.drawLayer(graphics, ratio, view, originX, originY, layer, null);
		}
	}

	/** Draws the hovered and the selected region's outline, and the one being edited. The mouse is NaN if it isn't on the map. */
	public void extractMap(GuiGraphicsExtractor graphics, double ratio, int guiScale, int width, int height, double mouseX, double mouseY) {
		this.hovered = null;
		if (this.editing()) {
			this.editor.extractMap(graphics, this.view, ratio, guiScale, width, height, mouseX, mouseY);
			return;
		}
		if (!Double.isNaN(mouseX)) {
			this.hovered = this.regionAt(mouseX, mouseY, ratio);
		}
		Region selected = this.panelShown() ? Regions.byId(RegionPanel.selected()) : null;
		if (this.hovered != null && this.hovered != selected) {
			this.outline(graphics, this.hovered, ratio, Math.max(1, guiScale), width, height);
		}
		if (selected != null && Regions.layer() != null) {
			this.outline(graphics, selected, ratio, Math.max(2, guiScale) + 1, width, height);
		}
	}

	private void outline(GuiGraphicsExtractor graphics, Region region, double ratio, int line, int width, int height) {
		List<float[]> points = new ArrayList<>();
		for (GeoPos corner : region.polygon()) {
			double[] xy = this.view.toScreen(corner);
			points.add(new float[] {(float) xy[0], (float) xy[1]});
		}
		float[] clip = {0, 0, (float) (width * ratio), (float) (height * ratio)};
		var pose = graphics.pose();
		pose.pushMatrix();
		pose.scale((float) (1 / ratio));
		SelectionOverlay.strokes(graphics, points, points.size(), line + 2, 0xB0101010, clip);
		SelectionOverlay.strokes(graphics, points, points.size(), line, 0xFFFFFFFF, clip);
		pose.popMatrix();
	}

	private Region regionAt(double guiX, double guiY, double ratio) {
		return Regions.at(this.view.fromScreen(guiX * ratio, guiY * ratio), HIT_DISTANCE * ratio / this.view.worldSize());
	}

	/**
	 * Draws the panel of the selected region (top left) and the editor's bar (bottom), if open.
	 *
	 * @param area where they may be: left, top, right, bottom
	 */
	public void extractPanels(GuiGraphicsExtractor graphics, int[] area, int mouseX, int mouseY, float partialTick) {
		if (this.editing()) {
			graphics.nextStratum();
			this.editor.extractBar(graphics, area[0], area[2], area[3], mouseX, mouseY);
		} else if (this.panelShown()) {
			graphics.nextStratum();
			this.panel.extract(graphics, area[0], area[1], Math.min(RegionPanel.PREFERRED_WIDTH, area[2] - area[0]), area[3] - area[1], mouseX, mouseY, partialTick);
		}
	}

	/**
	 * The middle of a button of the open panel or bar, by its label's translation key, in GUI units ({x, y}); null if there is
	 * none that can be used. For the game tests.
	 */
	public double[] button(String key) {
		return this.editing() ? this.editor.button(key) : this.panelShown() ? this.panel.button(key) : null;
	}

	/** The corners of the outline being edited. For the game tests. */
	public static List<GeoPos> draft() {
		return RegionEditor.active() ? RegionEditor.draft().points() : List.of();
	}

	public boolean overPanel(double mouseX, double mouseY) {
		return this.panelShown() && this.panel.contains(mouseX, mouseY) || this.editor.overBar(mouseX, mouseY);
	}

	/** The bottom of the panel under the toolbar, or 0 if it isn't open. */
	public int panelBottom() {
		return this.panelShown() ? this.panel.bounds()[1] + this.panel.bounds()[3] : 0;
	}

	/** Tooltip of the region under the mouse, or null. */
	public List<Component> tooltip() {
		if (this.hovered == null || this.panelShown() && this.hovered.id().equals(RegionPanel.selected())) {
			return null;
		}
		return List.of(RegionPanel.title(this.hovered), RegionPanel.status(this.hovered).copy().withColor(this.hovered.rgb()),
				Component.translatable("pantograph.bteg.click_for_details").withStyle(ChatFormatting.GRAY));
	}

	// Menus

	/** For the toolbar button's menu. */
	public List<MapContextMenu.Entry> toolbarEntries() {
		List<MapContextMenu.Entry> entries = new ArrayList<>();
		Component create = this.createReason(null);
		entries.add(new MapContextMenu.Entry(Component.translatable("pantograph.bteg.menu.draw"), create, () -> this.edit(RegionDraft.empty())));
		entries.add(new MapContextMenu.Entry(Component.translatable("pantograph.bteg.menu.from_selection"),
				create != null ? create : this.selectionReason(), this::fromSelection));
		entries.add(new MapContextMenu.Entry(Component.translatable("pantograph.bteg.menu.website"), null, () -> MapActions.browser.accept(Regions.page(null))));
		if (Regions.loggingIn()) {
			entries.add(new MapContextMenu.Entry(Component.translatable("pantograph.bteg.menu.cancel_login"), null, Regions::cancelLogin));
		} else if (Regions.loggedIn()) {
			entries.add(new MapContextMenu.Entry(Regions.username() == null ? Component.translatable("pantograph.bteg.menu.logout")
					: Component.translatable("pantograph.bteg.menu.logout_as", Regions.username()), null, Regions::logout));
			if (Regions.canConnectWorld()) {
				entries.add(new MapContextMenu.Entry(Component.translatable("pantograph.bteg.world.connect"), null, Regions::connectWorld));
			}
		} else {
			entries.add(new MapContextMenu.Entry(Component.translatable("pantograph.bteg.menu.login"), null, Regions::login));
		}
		return entries;
	}

	/** For the map's right-click menu at a spot. */
	public List<MapContextMenu.Entry> contextEntries(GeoPos target, double ratio) {
		if (this.editing() || Regions.layer() == null && !Regions.loggedIn()) {
			return List.of();
		}
		List<MapContextMenu.Entry> entries = new ArrayList<>();
		entries.add(MapContextMenu.Entry.header(Component.translatable("pantograph.sidebar.bteg")));
		Region region = Regions.at(target, HIT_DISTANCE * ratio / this.view.worldSize());
		if (region != null) {
			entries.add(new MapContextMenu.Entry(Component.translatable("pantograph.bteg.menu.details"), null, () -> this.select(region)));
		}
		entries.add(new MapContextMenu.Entry(Component.translatable("pantograph.bteg.menu.draw_here"), this.createReason(target), () -> {
			RegionDraft draft = RegionDraft.empty();
			draft.add(target);
			this.edit(draft);
		}));
		return entries;
	}

	private Component createReason(GeoPos where) {
		return this.editing() ? Component.translatable("pantograph.bteg.already_editing") : Regions.createUnavailableReason(where);
	}

	private Component selectionReason() {
		WorldEditSelection.Placed placed = WorldEditSelection.placed();
		return placed == null || !placed.closed() || placed.outline().size() < 3 ? Component.translatable("pantograph.bteg.no_selection") : null;
	}

	private void fromSelection() {
		if (this.selectionReason() != null) {
			return;
		}
		List<GeoPos> outline = RegionGeometry.simplified(WorldEditSelection.placed().outline(), SELECTION_TOLERANCE);
		if (outline.size() > RegionDraft.MAX_POINTS) {
			outline = RegionGeometry.simplified(outline, 5 * SELECTION_TOLERANCE);
		}
		RegionDraft draft = RegionDraft.of(outline);
		this.edit(draft);
		this.lookAt.accept(Region.of("", "default", false, null, draft.points()).spot());
	}

	private void edit(RegionDraft draft) {
		RegionEditor.start(draft);
		RegionPanel.close();
	}

	private void select(Region region) {
		CommandPanel.hide();
		this.panel.open(region.id());
	}

	// Input

	/** A click on the panel or the bar, which lie over the map's buttons. @return whether it was one */
	public boolean panelPressed(MouseButtonEvent event, boolean doubleClick, double ratio) {
		return this.panelShown() && this.panel.mouseClicked(event, doubleClick)
				|| this.editor.overBar(event.x(), event.y()) && this.editor.mousePressed(event, doubleClick, this.view, ratio);
	}

	/** A press on the map. @return whether it was used up; else it may turn out to be a {@link #clicked click} */
	public boolean mapPressed(MouseButtonEvent event, boolean doubleClick, double ratio) {
		return this.editing() && this.editor.mousePressed(event, doubleClick, this.view, ratio);
	}

	/** The left mouse button was pressed and released on the map without dragging it. */
	public void clicked(MouseButtonEvent event, double ratio) {
		if (this.editing()) {
			this.editor.clicked(event, this.view, ratio);
			return;
		}
		Region region = this.regionAt(event.x(), event.y(), ratio);
		if (region != null) {
			this.select(region);
		} else if (this.panelShown()) {
			RegionPanel.close();
		}
	}

	public boolean mouseDragged(MouseButtonEvent event, double ratio) {
		return this.editing() && this.editor.mouseDragged(event, this.view, ratio);
	}

	public boolean mouseReleased() {
		return this.editor.mouseReleased();
	}

	public boolean keyPressed(KeyEvent event) {
		return this.editing() ? this.editor.keyPressed(event) : this.panelShown() && this.panel.keyPressed(event);
	}

	public boolean charTyped(CharacterEvent event) {
		return this.panelShown() && this.panel.charTyped(event);
	}
}
