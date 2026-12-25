package com.alpsbte.pantograph.bteg;

import com.alpsbte.pantograph.commands.Ui;
import com.alpsbte.pantograph.map.MapView;
import com.alpsbte.pantograph.projection.GeoPos;
import com.alpsbte.pantograph.selection.SelectionOverlay;
import com.alpsbte.pantograph.server.Selections;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.InputConstants;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/**
 * Drawing a new region on the map, or changing the outline of one: points are added with clicks, dragged, and removed with
 * a right click; a bar at the bottom says what to do and saves it. What is drawn is kept while the map is closed. GUI
 * units, except where noted.
 */
final class RegionEditor {

	private static final int LINE = 0xFFFFD050;
	private static final int LINE_BAD = 0xFFFF5050;
	private static final int FILL = 0x40FFD050;
	private static final int EDGE = 0xB0101010;
	private static final double GRAB_DISTANCE = 5;
	private static final double SNAP_DISTANCE = 6;
	private static final int PADDING = 6;
	private static final int BUTTON_HEIGHT = 16;
	private static final long DISCARD_MILLIS = 4_000;

	/** The draft being edited, or null. Kept between openings of the map. */
	private static RegionDraft draft = null;
	private static boolean saving = false;
	/** The website warned about a trial plot: saving again does it anyway. */
	private static boolean plotConflict = false;

	/** A clickable area of the last frame. {@code label} is null for the close button. */
	private record Hit(Component label, int left, int top, int width, int height, Runnable action) {}

	private final Font font;
	/** Called with a region that was saved. */
	private final Consumer<RegionDetails> onSaved;
	private final List<Hit> hits = new ArrayList<>();
	private int[] bar = {0, 0, 0, 0};
	/** The point being dragged, or -1. */
	private int dragged = -1;
	private boolean dragStarted;
	private long discardUntil = 0;

	RegionEditor(Font font, Consumer<RegionDetails> onSaved) {
		this.font = font;
		this.onSaved = onSaved;
	}

	static boolean active() {
		return draft != null;
	}

	/** The region whose outline is being changed, or null. */
	static Region editing() {
		return draft == null ? null : draft.region();
	}

	static void start(RegionDraft what) {
		draft = what;
		saving = false;
		plotConflict = false;
	}

	/** Another website was configured: the answer to saving won't come. */
	static void stopWaiting() {
		saving = false;
	}

	static void stop() {
		draft = null;
	}

	/** For the game tests. */
	static RegionDraft draft() {
		return draft;
	}

	// Drawing

	/**
	 * Draws the outline over the map.
	 *
	 * @param ratio  view pixels per GUI unit
	 * @param mouseX NaN while the mouse is over something else
	 */
	void extractMap(GuiGraphicsExtractor graphics, MapView view, double ratio, int guiScale, int width, int height, double mouseX, double mouseY) {
		List<float[]> points = new ArrayList<>();
		for (GeoPos point : draft.points()) {
			double[] xy = view.toScreen(point);
			points.add(new float[] {(float) xy[0], (float) xy[1]});
		}
		boolean mouse = !Double.isNaN(mouseX) && !saving;
		int hovered = mouse ? this.pointAt(view, ratio, mouseX, mouseY) : -1;
		boolean drawing = !draft.closed();
		boolean bad = draft.points().size() >= 3 && draft.problem() == RegionDraft.Problem.SELF_INTERSECTING;
		int color = bad && !drawing ? LINE_BAD : LINE;

		var pose = graphics.pose();
		pose.pushMatrix();
		pose.scale((float) (1 / ratio));
		float[] clip = {0, 0, (float) (width * ratio), (float) (height * ratio)};
		int line = Math.max(2, guiScale);
		if (points.size() >= 3) {
			SelectionOverlay.fill(graphics, points, clip, FILL);
		}
		List<float[]> path = new ArrayList<>(points);
		if (drawing && mouse && !points.isEmpty() && this.dragged < 0) {
			// Where the next click would go.
			path.add(hovered == 0 && points.size() >= 3 ? points.getFirst() : new float[] {(float) (mouseX * ratio), (float) (mouseY * ratio)});
		}
		if (path.size() >= 2) {
			int edges = drawing ? path.size() - 1 : path.size();
			SelectionOverlay.strokes(graphics, path, edges, line + 2, EDGE, clip);
			SelectionOverlay.strokes(graphics, path, edges, line, color, clip);
		}
		if (!drawing && !saving && !draft.full()) {
			for (int i = 0; i < points.size(); i++) {
				float[] middle = middle(points, i);
				if (this.hasMiddle(points, i, guiScale)) {
					square(graphics, middle, 1.5f * guiScale, 0xFFFFE9B0, guiScale);
				}
			}
		}
		for (int i = 0; i < points.size(); i++) {
			boolean first = drawing && i == 0 && points.size() >= 3;
			square(graphics, points.get(i), (i == hovered || i == this.dragged ? 3.5f : first ? 3f : 2.5f) * guiScale, first ? 0xFF22C55E : 0xFFFFFFFF, guiScale);
		}
		pose.popMatrix();
	}

	private static void square(GuiGraphicsExtractor graphics, float[] at, float half, int color, int guiScale) {
		int x = Math.round(at[0]);
		int y = Math.round(at[1]);
		int side = Math.round(half);
		graphics.fill(x - side - guiScale, y - side - guiScale, x + side + guiScale, y + side + guiScale, 0xFF101010);
		graphics.fill(x - side, y - side, x + side, y + side, color);
	}

	private static float[] middle(List<float[]> points, int i) {
		float[] a = points.get(i);
		float[] b = points.get((i + 1) % points.size());
		return new float[] {(a[0] + b[0]) / 2, (a[1] + b[1]) / 2};
	}

	/** Only edges with room between their ends have a handle in the middle. */
	private boolean hasMiddle(List<float[]> points, int i, double pixelsPerUnit) {
		float[] a = points.get(i);
		float[] b = points.get((i + 1) % points.size());
		return Math.hypot(a[0] - b[0], a[1] - b[1]) > 5 * GRAB_DISTANCE * pixelsPerUnit;
	}

	/** The bar: what is being drawn, what to do, and the buttons; centred between {@code left} and {@code right}. */
	void extractBar(GuiGraphicsExtractor graphics, int left, int right, int bottom, int mouseX, int mouseY) {
		this.hits.clear();
		Component title = Component.translatable(draft.region() == null ? "pantograph.bteg.edit.new" : "pantograph.bteg.edit.change");
		int count = draft.points().size();
		if (count >= 3) {
			title = title.copy().append(Component.literal("  " + area(RegionGeometry.area(draft.points()))).withStyle(ChatFormatting.GRAY));
		}
		// It goes to buildtheearth.net, for one of the player's build teams there.
		boolean abroad = draft.region() == null && draft.closed() && Regions.abroad(draft.points());
		Component noTeam = abroad ? Regions.worldCreateUnavailableReason() : null;
		boolean connect = noTeam != null && Regions.canConnectWorld();
		Component team = abroad && noTeam == null ? Component.translatable("pantograph.bteg.world.team", Regions.team().name())
				: connect ? Component.translatable("pantograph.bteg.world.connect") : null;
		Component hint = noTeam != null && draft.problem() == null ? noTeam : this.hint();
		boolean warning = plotConflict || draft.closed() && draft.problem() != null || noTeam != null;

		boolean armed = System.currentTimeMillis() < this.discardUntil;
		Component save = Component.translatable(saving ? "pantograph.bteg.edit.saving" : plotConflict ? "pantograph.bteg.edit.save_anyway" : "pantograph.bteg.edit.save");
		Component undo = Component.translatable("pantograph.bteg.edit.undo");
		Component cancel = Component.translatable(armed ? "pantograph.bteg.edit.discard" : "pantograph.bteg.edit.cancel");
		int saveWidth = Ui.buttonWidth(this.font, save);
		int undoWidth = Ui.buttonWidth(this.font, undo);
		int cancelWidth = Ui.buttonWidth(this.font, cancel);
		int buttons = saveWidth + undoWidth + cancelWidth + 8;

		int inner = Math.min(right - left - 2 * PADDING, Math.max(buttons, 260));
		List<FormattedCharSequence> lines = this.font.split(hint, inner);
		int width = inner + 2 * PADDING;
		int teamHeight = team == null ? 0 : BUTTON_HEIGHT + 4;
		int height = 2 * PADDING + this.font.lineHeight + 3 + lines.size() * this.font.lineHeight + 5 + teamHeight + BUTTON_HEIGHT;
		int x = left + (right - left - width) / 2;
		int y = bottom - height;
		this.bar = new int[] {x, y, width, height};
		graphics.fill(x, y, x + width, y + height, Ui.BACKGROUND);
		graphics.outline(x, y, width, height, Ui.BORDER);
		int top = y + PADDING;
		graphics.text(this.font, title, x + PADDING, top, Ui.TEXT, false);
		top += this.font.lineHeight + 3;
		for (FormattedCharSequence line : lines) {
			graphics.text(this.font, line, x + PADDING, top, warning ? Ui.WARNING : Ui.TEXT_DIM, false);
			top += this.font.lineHeight;
		}
		top += 5;
		if (team != null) {
			Component label = Component.literal(Ui.fit(this.font, team.getString(), inner - 12));
			// The label as it is, for finding the button by its translation key.
			boolean fits = this.font.width(team) <= inner - 12;
			this.button(graphics, fits ? team : label, x + PADDING, top, Ui.buttonWidth(this.font, fits ? team : label), !saving, connect, mouseX, mouseY,
					connect ? Regions::connectWorld : Regions::nextTeam);
			top += teamHeight;
		}
		int buttonLeft = x + PADDING;
		this.button(graphics, save, buttonLeft, top, saveWidth, !saving && draft.closed() && draft.problem() == null && noTeam == null && (draft.region() == null || draft.changed()),
				true, mouseX, mouseY, this::save);
		buttonLeft += saveWidth + 4;
		this.button(graphics, undo, buttonLeft, top, undoWidth, !saving && draft.canUndo(), false, mouseX, mouseY, this::undo);
		buttonLeft += undoWidth + 4;
		this.button(graphics, cancel, buttonLeft, top, cancelWidth, !saving, false, mouseX, mouseY, this::cancel);
	}

	private Component hint() {
		if (plotConflict) {
			return Component.translatable("pantograph.bteg.error.trial_plot_conflict");
		}
		if (draft.full()) {
			return Component.translatable("pantograph.bteg.edit.full", RegionDraft.MAX_POINTS);
		}
		if (draft.closed()) {
			return Component.translatable(draft.problem() == RegionDraft.Problem.SELF_INTERSECTING ? "pantograph.bteg.error.self_intersecting"
					: "pantograph.bteg.edit.hint_change");
		}
		return Component.translatable(draft.points().size() < 3 ? "pantograph.bteg.edit.hint_draw" : "pantograph.bteg.edit.hint_close");
	}

	private void button(GuiGraphicsExtractor graphics, Component label, int left, int top, int width, boolean enabled, boolean primary,
			int mouseX, int mouseY, Runnable action) {
		Ui.button(graphics, this.font, label, left, top, width, BUTTON_HEIGHT, Ui.inside(mouseX, mouseY, left, top, width, BUTTON_HEIGHT), enabled, primary);
		if (enabled) {
			this.hits.add(new Hit(label, left, top, width, BUTTON_HEIGHT, action));
		}
	}

	/** "1,234 m²", or in hectares and square kilometres. */
	static String area(double squareMetres) {
		if (squareMetres < 100_000) {
			return String.format(Locale.getDefault(), "%,.0f m²", squareMetres);
		}
		return squareMetres < 1_000_000 ? String.format(Locale.getDefault(), "%,.1f ha", squareMetres / 10_000)
				: String.format(Locale.getDefault(), "%,.2f km²", squareMetres / 1_000_000);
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

	boolean overBar(double mouseX, double mouseY) {
		return active() && Ui.inside(mouseX, mouseY, this.bar[0], this.bar[1], this.bar[2], this.bar[3]);
	}

	// Input

	private int pointAt(MapView view, double ratio, double mouseX, double mouseY) {
		int nearest = -1;
		double best = GRAB_DISTANCE;
		for (int i = 0; i < draft.points().size(); i++) {
			double[] xy = view.toScreen(draft.points().get(i));
			double distance = Math.max(Math.abs(xy[0] / ratio - mouseX), Math.abs(xy[1] / ratio - mouseY));
			if (distance <= best) {
				best = distance;
				nearest = i;
			}
		}
		return nearest;
	}

	/** @return whether the click was used up; else it may become a drag of the map or a {@link #clicked click on it} */
	boolean mousePressed(MouseButtonEvent event, boolean doubleClick, MapView view, double ratio) {
		if (this.overBar(event.x(), event.y())) {
			if (event.button() == InputConstants.MOUSE_BUTTON_LEFT) {
				for (Hit hit : List.copyOf(this.hits)) {
					if (Ui.inside(event.x(), event.y(), hit.left(), hit.top(), hit.width(), hit.height())) {
						hit.action().run();
						break;
					}
				}
			}
			return true;
		}
		if (saving) {
			return false;
		}
		int point = this.pointAt(view, ratio, event.x(), event.y());
		if (event.button() == InputConstants.MOUSE_BUTTON_RIGHT) {
			if (point < 0) {
				return false;
			}
			if (!draft.remove(point)) {
				Selections.message(Component.translatable("pantograph.bteg.edit.keep_three"), true);
			}
			plotConflict = false;
			return true;
		}
		if (event.button() != InputConstants.MOUSE_BUTTON_LEFT) {
			return false;
		}
		if (!draft.closed() && (point == 0 || doubleClick) && draft.close()) {
			return true;
		}
		if (point >= 0) {
			this.dragged = point;
			this.dragStarted = false;
			return true;
		}
		if (draft.closed() && !draft.full()) {
			List<float[]> points = draft.points().stream().map(pos -> {
				double[] xy = view.toScreen(pos);
				return new float[] {(float) (xy[0] / ratio), (float) (xy[1] / ratio)};
			}).toList();
			for (int i = 0; i < points.size(); i++) {
				float[] middle = middle(points, i);
				if (this.hasMiddle(points, i, 1) && Math.abs(middle[0] - event.x()) <= GRAB_DISTANCE && Math.abs(middle[1] - event.y()) <= GRAB_DISTANCE) {
					draft.insert(i + 1, view.fromScreen(event.x() * ratio, event.y() * ratio));
					plotConflict = false;
					this.dragged = i + 1;
					// Taken back together with the new point.
					this.dragStarted = true;
					return true;
				}
			}
		}
		return false;
	}

	/** The mouse was pressed and released on the map without moving it. */
	void clicked(MouseButtonEvent event, MapView view, double ratio) {
		if (!saving && !draft.closed()) {
			draft.add(this.target(event, view, ratio));
		}
	}

	/** Where the mouse points, or the corner of another region close to it; not with Shift. */
	private GeoPos target(MouseButtonEvent event, MapView view, double ratio) {
		GeoPos pos = view.fromScreen(event.x() * ratio, event.y() * ratio);
		return event.hasShiftDown() ? pos : Regions.snapped(pos, SNAP_DISTANCE * ratio / view.worldSize(), draft.region());
	}

	boolean mouseDragged(MouseButtonEvent event, MapView view, double ratio) {
		if (this.dragged < 0) {
			return false;
		}
		if (this.dragged < draft.points().size()) {
			draft.move(this.dragged, this.target(event, view, ratio), !this.dragStarted);
			this.dragStarted = true;
			plotConflict = false;
		}
		return true;
	}

	boolean mouseReleased() {
		boolean dragging = this.dragged >= 0;
		this.dragged = -1;
		return dragging;
	}

	boolean keyPressed(KeyEvent event) {
		boolean ctrl = event.hasControlDownWithQuirk();
		if (event.key() == InputConstants.KEY_ESCAPE) {
			this.cancel();
			return true;
		}
		if (event.key() == InputConstants.KEY_RETURN || event.key() == InputConstants.KEY_NUMPADENTER) {
			if (!draft.closed()) {
				draft.close();
			} else {
				this.save();
			}
			return true;
		}
		// Not the selection's shortcuts while drawing.
		if (event.key() == InputConstants.KEY_BACKSPACE && !ctrl || event.keycode() == 'z' && ctrl && !event.hasShiftDown()) {
			this.undo();
			return true;
		}
		return event.keycode() == 'z' && ctrl || event.keycode() == 'c' && !ctrl;
	}

	private void undo() {
		if (!saving && this.dragged < 0) {
			draft.undo();
			plotConflict = false;
		}
	}

	/** Leaves it; asks first if there is something to lose. */
	private void cancel() {
		if (saving) {
			return;
		}
		long now = System.currentTimeMillis();
		if (draft.changed() && draft.points().size() > 1 && now >= this.discardUntil) {
			this.discardUntil = now + DISCARD_MILLIS;
			return;
		}
		this.discardUntil = 0;
		this.dragged = -1;
		stop();
	}

	private void save() {
		if (saving || !draft.closed() || draft.problem() != null || draft.region() != null && !draft.changed()) {
			return;
		}
		if (draft.region() == null && Regions.abroad(draft.points()) && Regions.worldCreateUnavailableReason() != null) {
			return;
		}
		RegionDraft saved = draft;
		saving = true;
		Consumer<RegionDetails> done = details -> {
			Selections.info(Component.translatable(saved.region() == null ? "pantograph.bteg.created" : "pantograph.bteg.saved"));
			if (draft == saved) {
				saving = false;
				stop();
			}
			this.onSaved.accept(details);
		};
		Consumer<MapApi.Failure> failed = problem -> {
			if (draft != saved) {
				return;
			}
			saving = false;
			if (problem.code().equals("TRIAL_PLOT_CONFLICT")) {
				plotConflict = true;
			} else {
				Selections.message(Regions.error(problem), true);
			}
		};
		if (saved.region() == null) {
			Regions.create(saved.points(), plotConflict, done, failed);
		} else {
			JsonObject changes = new JsonObject();
			changes.add("polygon", MapApi.polygon(saved.points()));
			changes.addProperty("force", plotConflict);
			Regions.change(saved.region().id(), changes, done, failed);
		}
	}
}
