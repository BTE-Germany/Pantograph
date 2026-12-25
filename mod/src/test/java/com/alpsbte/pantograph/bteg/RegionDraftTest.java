package com.alpsbte.pantograph.bteg;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.alpsbte.pantograph.projection.GeoPos;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class RegionDraftTest {

	private static final GeoPos A = new GeoPos(50.0, 8.0);
	private static final GeoPos B = new GeoPos(50.0, 8.001);
	private static final GeoPos C = new GeoPos(50.001, 8.001);
	private static final GeoPos D = new GeoPos(50.001, 8.0);

	private static RegionDraft drawn(GeoPos... points) {
		RegionDraft draft = RegionDraft.empty();
		for (GeoPos point : points) {
			draft.add(point);
		}
		return draft;
	}

	@Test
	void drawsAndCloses() {
		RegionDraft draft = drawn(A, B);
		assertFalse(draft.close());
		assertEquals(RegionDraft.Problem.TOO_FEW_POINTS, draft.problem());
		draft.add(C);
		draft.add(C); // a double click
		assertEquals(List.of(A, B, C), draft.points());
		assertTrue(draft.close());
		assertNull(draft.problem());
		draft.add(D);
		assertEquals(3, draft.points().size(), "a closed outline gets no more points at its end");
	}

	@Test
	void undoesStepByStep() {
		RegionDraft draft = drawn(A, B, C, D);
		draft.close();
		draft.move(0, new GeoPos(49.9, 8), true);
		draft.move(0, new GeoPos(49.8, 8), false);
		draft.move(0, new GeoPos(49.7, 8), false);
		draft.undo();
		assertEquals(A, draft.points().getFirst(), "one drag is one step");
		assertTrue(draft.closed());
		draft.undo();
		assertFalse(draft.closed());
		draft.undo();
		assertEquals(List.of(A, B, C), draft.points());
		while (draft.canUndo()) {
			draft.undo();
		}
		assertFalse(draft.changed());
	}

	@Test
	void keepsThreeCorners() {
		RegionDraft draft = RegionDraft.of(List.of(A, B, C, D));
		assertTrue(draft.remove(3));
		assertFalse(draft.remove(0));
		assertEquals(List.of(A, B, C), draft.points());
	}

	@Test
	void knowsWhetherARegionChanged() {
		RegionDraft draft = RegionDraft.of(Region.of("1", "default", false, null, List.of(A, B, C, D)));
		assertFalse(draft.changed());
		draft.insert(1, new GeoPos(49.9995, 8.0005));
		assertTrue(draft.changed());
		assertEquals(5, draft.points().size());
		draft.undo();
		assertFalse(draft.changed());
	}

	@Test
	void findsOutlinesThatCrossThemselves() {
		assertFalse(RegionGeometry.crossesItself(List.of(A, B, C, D)));
		assertTrue(RegionGeometry.crossesItself(List.of(A, C, B, D)), "bow tie");
		assertTrue(RegionGeometry.crossesItself(List.of(A, B, C, B, D)), "there and back");
		assertTrue(RegionGeometry.crossesItself(List.of(A, B, C, new GeoPos(50.0, 8.0005), D)), "touches its own edge");
		assertEquals(RegionDraft.Problem.SELF_INTERSECTING, RegionDraft.of(List.of(A, C, B, D)).problem());
	}

	@Test
	void measuresArea() {
		// 0.001° of latitude are 111.195 m, of longitude cos(50°) of that.
		assertEquals(111.195 * 111.195 * Math.cos(Math.toRadians(50)), RegionGeometry.area(List.of(A, B, C, D)), 5);
	}

	@Test
	void dropsPointsAlongEdges() {
		List<GeoPos> dense = new ArrayList<>();
		// Starts in the middle of an edge, as a selection's outline may.
		for (double t = 0.5; t < 1; t += 0.1) dense.add(between(A, B, t));
		for (double t = 0; t < 1; t += 0.1) dense.add(between(B, C, t));
		for (double t = 0; t < 1; t += 0.1) dense.add(between(C, D, t));
		for (double t = 0; t < 1; t += 0.1) dense.add(between(D, A, t));
		for (double t = 0; t < 0.45; t += 0.1) dense.add(between(A, B, t));
		assertEquals(List.of(B, C, D, A), RegionGeometry.simplified(dense, 0.4));
		assertEquals(List.of(A, B, C), RegionGeometry.simplified(List.of(A, B, C), 0.4));
	}

	private static GeoPos between(GeoPos a, GeoPos b, double t) {
		return new GeoPos(a.lat() + (b.lat() - a.lat()) * t, a.lon() + (b.lon() - a.lon()) * t);
	}
}
