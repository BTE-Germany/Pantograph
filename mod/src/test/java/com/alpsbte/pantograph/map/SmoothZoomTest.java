package com.alpsbte.pantograph.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.alpsbte.pantograph.projection.GeoPos;
import org.junit.jupiter.api.Test;

class SmoothZoomTest {

	/** 60 frames per second. */
	private static final long FRAME = 16_666_667;

	private final MapView view = new MapView(12, 2, 20);
	private final SmoothZoom zoom = new SmoothZoom(this.view);

	SmoothZoomTest() {
		this.view.setViewport(1920, 1080);
		this.view.setCenter(new GeoPos(50.1109, 8.6821));
	}

	/** @return the number of frames it took */
	private int finish(long start) {
		int frames = 0;
		while (this.zoom.running()) {
			double before = this.view.zoom();
			this.zoom.step(start + ++frames * FRAME);
			assertTrue(Math.abs(this.view.zoom() - before) < 0.5, "a jump instead of a glide");
			assertTrue(frames < 100, "never arrives");
		}
		return frames;
	}

	@Test
	void glidesToTheTargetKeepingTheAnchorInPlace() {
		GeoPos anchor = this.view.fromScreen(300, 200);
		this.zoom.zoomAround(300, 200, 1, 0);
		assertEquals(12, this.view.zoom());
		this.zoom.step(FRAME);
		assertTrue(this.view.zoom() > 12.1 && this.view.zoom() < 12.5);
		double[] xy = this.view.toScreen(anchor);
		assertEquals(300, xy[0], 1e-5);
		assertEquals(200, xy[1], 1e-5);
		int frames = this.finish(FRAME);
		assertEquals(13, this.view.zoom());
		assertTrue(frames > 5 && frames < 45, frames + " frames");
		xy = this.view.toScreen(anchor);
		assertEquals(300, xy[0], 1e-5);
		assertEquals(200, xy[1], 1e-5);
	}

	@Test
	void stepsAddUpAndStopAtTheLimits() {
		this.zoom.zoomCentered(0.5, 0);
		this.zoom.step(FRAME);
		this.zoom.zoomCentered(0.5, FRAME);
		assertEquals(13, this.zoom.target());
		this.zoom.zoomCentered(50, FRAME);
		assertEquals(20, this.zoom.target());
		this.zoom.zoomCentered(-1, FRAME);
		assertEquals(19, this.zoom.target());
	}

	@Test
	void restsWithoutATarget() {
		assertFalse(this.zoom.running());
		this.zoom.step(FRAME);
		assertEquals(12, this.view.zoom());
		// Idle time before the first step doesn't count: it would be a jump.
		this.zoom.zoomCentered(3, 1000 * FRAME);
		this.zoom.step(1001 * FRAME);
		assertTrue(this.view.zoom() < 13);
	}
}
