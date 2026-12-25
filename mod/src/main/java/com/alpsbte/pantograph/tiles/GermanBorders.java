package com.alpsbte.pantograph.tiles;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** Where the German states are, by their two letters. From the BKG's VG1000 (see THIRD_PARTY_NOTICES.md). Read when first used. */
public final class GermanBorders {

	private static final String FILE = "/assets/pantograph/geo/german_states.json";

	static final Map<String, GeoArea> STATES = read();

	private GermanBorders() {}

	/** Whether a spot is in Germany, to within some hundred metres. */
	public static boolean contain(double lat, double lon) {
		GeoBounds spot = new GeoBounds(lat, lon, lat, lon);
		return STATES.values().stream().anyMatch(state -> state.bounds().contains(spot) && state.contains(lat, lon));
	}

	private static Map<String, GeoArea> read() {
		try (InputStream in = GermanBorders.class.getResourceAsStream(FILE)) {
			if (in == null) {
				throw new IllegalStateException("Missing " + FILE);
			}
			// Per state its rings of [lon, lat].
			Map<String, List<double[][]>> states = new Gson().fromJson(new InputStreamReader(in, StandardCharsets.UTF_8),
					new TypeToken<Map<String, List<double[][]>>>() {}.getType());
			return states.entrySet().stream().collect(Collectors.toUnmodifiableMap(Map.Entry::getKey,
					state -> new GeoArea(state.getValue().stream().map(GermanBorders::flat).toList())));
		} catch (IOException e) {
			throw new IllegalStateException("Could not read " + FILE, e);
		}
	}

	private static double[] flat(double[][] points) {
		double[] flat = new double[2 * points.length];
		for (int i = 0; i < points.length; i++) {
			flat[2 * i] = points[i][0];
			flat[2 * i + 1] = points[i][1];
		}
		return flat;
	}
}
