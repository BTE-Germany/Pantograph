package com.alpsbte.pantograph.tiles;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Year;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The orthophotos of the German states' survey offices (20 cm per pixel): each has a service of its own for its state, all
 * open data. The states' borders are from the BKG's VG1000 (see THIRD_PARTY_NOTICES.md).
 */
final class GermanOrthophotos {

	private static final String BORDERS = "/assets/pantograph/geo/german_states.json";

	private GermanOrthophotos() {}

	/** One state's service. The credits are worded as each office asks. */
	private record State(String id, String service, String layers, String parameters, String credit, String brief) {

		State(String id, String service, String layers, String credit, String brief) {
			this(id, service, layers, "", credit, brief);
		}
	}

	private static List<State> states() {
		// Several ask for the year the data was fetched in.
		int year = Year.now().getValue();
		return List.of(
				new State("BW", "https://owsproxy.lgl-bw.de/owsproxy/ows/WMS_LGL-BW_ATKIS_DOP_20_C", "IMAGES_DOP_20_RGB",
						"LGL-BW (" + year + ") dl-de/by-2-0, www.lgl-bw.de", "LGL-BW"),
				new State("BY", "https://geoservices.bayern.de/od/wms/dop/v1/dop20", "by_dop20c",
						"© Bayerische Vermessungsverwaltung, CC BY 4.0", "© Bayer. Vermessungsverw."),
				// Before Brandenburg, whose service has Berlin too, but older.
				new State("BE", "https://gdi.berlin.de/services/wms/truedop_2024", "truedop_2024",
						"Geoportal Berlin, dl-de/zero-2-0", "Geoportal Berlin"),
				new State("BB", "https://isk.geobasis-bb.de/mapproxy/dop20c/service/wms", "bebb_dop20c",
						"© GeoBasis-DE/LGB, dl-de/by-2-0", "© GeoBasis-DE/LGB"),
				new State("HB", "https://geodienste.bremen.de/wms_dop20_2023", "DOP20_2023_HB,DOP20_2023_BHV",
						"Landesamt GeoInformation Bremen, CC BY 4.0", "GeoInformation Bremen"),
				// The year is fixed: the service's images of some other years are satellite images under a closed license.
				new State("HH", "https://geodienste.hamburg.de/wms_dop_zeitreihe_belaubt", "dop_zeitreihe_belaubt", "&TIME=2024",
						"Freie und Hansestadt Hamburg, LGV, dl-de/by-2-0", "Hamburg, LGV"),
				// The group: its layer with 20 cm is only drawn close up.
				new State("HE", "https://www.gds-srv.hessen.de/cgi-bin/lika-services/ogc-free-images.ows", "wms_he_dop",
						"© HVBG Hessen", "© HVBG Hessen"),
				new State("MV", "https://www.geodaten-mv.de/dienste/adv_dop", "mv_dop",
						"© GeoBasis-DE/M-V " + year + ", CC BY 4.0", "© GeoBasis-DE/M-V"),
				new State("NI", "https://opendata.lgln.niedersachsen.de/doorman/noauth/dop_wms", "ni_dop20",
						"LGLN (" + year + ") CC BY 4.0", "LGLN"),
				new State("NW", "https://www.wms.nrw.de/geobasis/wms_nw_dop", "nw_dop_rgb",
						"Geobasis NRW, dl-de/zero-2-0", "Geobasis NRW"),
				new State("RP", "https://geo4.service24.rlp.de/wms/rp_dop20.fcgi", "rp_dop20",
						"© GeoBasis-DE / LVermGeoRP (" + year + "), dl-de/by-2-0, www.lvermgeo.rlp.de", "© GeoBasis-DE / LVermGeoRP"),
				new State("SL", "https://geoportal.saarland.de/freewms/dop2023", "sl_dop20_rgb",
						"© GeoBasis DE/LVGL-SL (" + year + "), dl-de/by-2-0", "© GeoBasis DE/LVGL-SL"),
				new State("SN", "https://geodienste.sachsen.de/wms_geosn_dop-rgb/guest", "sn_dop_020",
						"© GeoSN, dl-de/by-2-0", "© GeoSN"),
				new State("ST", "https://www.geodatenportal.sachsen-anhalt.de/wss/service/ST_LVermGeo_DOP_WMS_OpenData/guest", "lsa_lvermgeo_dop20_2",
						"© GeoBasis-DE / LVermGeo ST, dl-de/by-2-0", "© GeoBasis-DE / LVermGeo ST"),
				new State("SH", "https://dienste.gdi-sh.de/WMS_SH_DOP20col_OpenGBD", "sh_dop20_rgb",
						"© GeoBasis-DE/LVermGeo SH/CC BY 4.0", "© GeoBasis-DE/LVermGeo SH"),
				new State("TH", "https://www.geoproxy.geoportal-th.de/geoproxy/services/DOP20", "th_dop",
						"© GDI-Th, CC BY 4.0", "© GDI-Th"));
	}

	static TileMosaic mosaic() {
		Map<String, List<double[][]>> borders = borders();
		List<TileMosaic.Part> parts = new ArrayList<>();
		for (State state : states()) {
			List<double[]> rings = borders.get(state.id()).stream().map(GermanOrthophotos::flat).toList();
			parts.add(new TileMosaic.Part(state.id(), new GeoArea(rings), state.service(), state.layers(), state.parameters(),
					state.id().equals("TH"),
					new Credit(state.credit(), state.brief())));
		}
		return new TileMosaic(parts);
	}

	private static double[] flat(double[][] points) {
		double[] flat = new double[2 * points.length];
		for (int i = 0; i < points.length; i++) {
			flat[2 * i] = points[i][0];
			flat[2 * i + 1] = points[i][1];
		}
		return flat;
	}

	/** Per state its rings of [lon, lat]. */
	private static Map<String, List<double[][]>> borders() {
		try (InputStream in = GermanOrthophotos.class.getResourceAsStream(BORDERS)) {
			if (in == null) {
				throw new IllegalStateException("Missing " + BORDERS);
			}
			return new Gson().fromJson(new InputStreamReader(in, StandardCharsets.UTF_8), new TypeToken<Map<String, List<double[][]>>>() {}.getType());
		} catch (IOException e) {
			throw new IllegalStateException("Could not read " + BORDERS, e);
		}
	}
}
