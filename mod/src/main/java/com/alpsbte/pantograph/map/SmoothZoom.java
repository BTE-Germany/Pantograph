package com.alpsbte.pantograph.map;

/**
 * Zooms a {@link MapView} smoothly: each step moves the target, and the view glides there, fast at first. The spot
 * under the mouse stays in place all the way. Pure math, no Minecraft classes.
 */
public final class SmoothZoom {

	/** Time for the view to get about two thirds of the way to the target. */
	private static final double EASE_MILLIS = 70;
	/** Longest time one frame can count for, so the zoom still glides after a stutter. */
	private static final double MAX_FRAME_MILLIS = 50;
	/** Close enough to the target to be there: less than a pixel at the edge of a large screen. */
	private static final double DONE = 0.0005;

	private final MapView view;
	private double target;
	/** What stays in place, in view pixels; NaN for the center. */
	private double anchorX = Double.NaN;
	private double anchorY = Double.NaN;
	private long lastFrame;

	public SmoothZoom(MapView view) {
		this.view = view;
		this.target = view.zoom();
	}

	/** The zoom the view is on the way to. */
	public double target() {
		return this.target;
	}

	/** Zooms by {@code delta} levels more, keeping the point under the screen position in place. */
	public void zoomAround(double screenX, double screenY, double delta, long nanos) {
		if (!this.running()) {
			this.lastFrame = nanos;
		}
		this.target = Math.clamp(this.target + delta, this.view.minZoom(), this.view.maxZoom());
		this.anchorX = screenX;
		this.anchorY = screenY;
	}

	/** Zooms by {@code delta} levels more, keeping the center in place. */
	public void zoomCentered(double delta, long nanos) {
		this.zoomAround(Double.NaN, Double.NaN, delta, nanos);
	}

	/** From here on the center stays in place, e.g. because the map was moved elsewhere. */
	public void keepCenter() {
		this.anchorX = Double.NaN;
		this.anchorY = Double.NaN;
	}

	public boolean running() {
		return this.view.zoom() != this.target;
	}

	/** Moves the view on; once per frame, before drawing. */
	public void step(long nanos) {
		if (!this.running()) {
			return;
		}
		double millis = Math.clamp((nanos - this.lastFrame) / 1e6, 0, MAX_FRAME_MILLIS);
		this.lastFrame = nanos;
		double left = this.target - this.view.zoom();
		double delta = left * (1 - Math.exp(-millis / EASE_MILLIS));
		boolean arrived = Math.abs(left - delta) < DONE;
		this.view.zoomAround(Double.isNaN(this.anchorX) ? this.view.width() / 2 : this.anchorX,
				Double.isNaN(this.anchorY) ? this.view.height() / 2 : this.anchorY, arrived ? left : delta);
		if (arrived) {
			// Exactly there: adding up steps may be off by a rounding error.
			this.view.setZoom(this.target);
		}
	}
}
