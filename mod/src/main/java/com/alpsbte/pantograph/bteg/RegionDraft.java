package com.alpsbte.pantograph.bteg;

import com.alpsbte.pantograph.projection.GeoPos;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/** The outline of a region being drawn or changed, with undo. */
final class RegionDraft {

	/** As many as the website takes. */
	static final int MAX_POINTS = 1000;
	private static final int MAX_UNDO = 200;

	enum Problem { TOO_FEW_POINTS, SELF_INTERSECTING }

	private record State(List<GeoPos> points, boolean closed) {}

	/** The region being changed, or null for a new one. */
	private final Region region;
	private final State original;
	private State state;
	private final Deque<State> undo = new ArrayDeque<>();
	/** What is wrong with the current state, once asked for. */
	private Problem problem;
	private State checked;

	private RegionDraft(Region region, State state) {
		this.region = region;
		this.original = state;
		this.state = state;
	}

	/** A new region, to be drawn point by point. */
	static RegionDraft empty() {
		return new RegionDraft(null, new State(List.of(), false));
	}

	/** A new region with a finished outline. */
	static RegionDraft of(List<GeoPos> outline) {
		RegionDraft draft = empty();
		draft.change(outline.stream().map(RegionDraft::rounded).toList(), true);
		return draft;
	}

	static RegionDraft of(Region region) {
		return new RegionDraft(region, new State(region.polygon(), true));
	}

	Region region() {
		return this.region;
	}

	List<GeoPos> points() {
		return this.state.points();
	}

	/** Whether the outline is complete; else points are added at its end. */
	boolean closed() {
		return this.state.closed();
	}

	boolean changed() {
		return !this.state.equals(this.original);
	}

	boolean full() {
		return this.points().size() >= MAX_POINTS;
	}

	private void change(List<GeoPos> points, boolean closed) {
		this.keepForUndo();
		this.state = new State(List.copyOf(points), closed);
	}

	private void keepForUndo() {
		this.undo.push(this.state);
		if (this.undo.size() > MAX_UNDO) {
			this.undo.removeLast();
		}
	}

	/** Adds a point at the end; not twice the same. */
	void add(GeoPos point) {
		GeoPos rounded = rounded(point);
		if (this.closed() || this.full() || !this.points().isEmpty() && this.points().getLast().equals(rounded)) {
			return;
		}
		List<GeoPos> points = new ArrayList<>(this.points());
		points.add(rounded);
		this.change(points, false);
	}

	/** Connects the last point with the first. @return whether there are enough for that */
	boolean close() {
		if (this.points().size() < 3) {
			return false;
		}
		if (!this.closed()) {
			this.change(this.points(), true);
		}
		return true;
	}

	/** Adds a point before the one at {@code index}. */
	void insert(int index, GeoPos point) {
		if (this.full()) {
			return;
		}
		List<GeoPos> points = new ArrayList<>(this.points());
		points.add(index, rounded(point));
		this.change(points, this.closed());
	}

	/** Moves a point; the steps of one drag are undone together. */
	void move(int index, GeoPos to, boolean firstStep) {
		if (firstStep) {
			this.keepForUndo();
		}
		List<GeoPos> points = new ArrayList<>(this.points());
		points.set(index, rounded(to));
		this.state = new State(List.copyOf(points), this.closed());
	}

	/** Removes a point. A complete outline keeps three. @return whether it did */
	boolean remove(int index) {
		if (this.closed() && this.points().size() <= 3) {
			return false;
		}
		List<GeoPos> points = new ArrayList<>(this.points());
		points.remove(index);
		this.change(points, this.closed());
		return true;
	}

	boolean canUndo() {
		return !this.undo.isEmpty();
	}

	void undo() {
		if (this.canUndo()) {
			this.state = this.undo.pop();
		}
	}

	/** Why it can't be saved as it is, or null if it can. */
	Problem problem() {
		if (this.checked != this.state) {
			this.checked = this.state;
			this.problem = this.points().size() < 3 ? Problem.TOO_FEW_POINTS
					: RegionGeometry.crossesItself(this.points()) ? Problem.SELF_INTERSECTING : null;
		}
		return this.problem;
	}

	/** To about a centimetre, as the website keeps it. */
	private static GeoPos rounded(GeoPos pos) {
		return new GeoPos(Math.round(pos.lat() * 1e7) / 1e7, Math.round(pos.lon() * 1e7) / 1e7);
	}
}
