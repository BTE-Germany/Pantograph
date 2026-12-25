package com.alpsbte.pantograph.tiles.vector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ExpressionTest {

	private static final VectorTile.Feature ROAD = new TestTile().layer("roads")
			.feature(2, Map.of("class", "primary", "ref", "B 96", "rank", 3, "ramp", true, "name:latin", "Hauptstraße"), new int[] {0, 0, 10, 10})
			.build().features("roads").getFirst();

	private static Object value(String json, double zoom) {
		return Expression.compile(JsonParser.parseString(json.replace('\'', '"'))).evaluate(new Expression.Scope(zoom, ROAD));
	}

	private static boolean matches(String filter) {
		return Expression.compileFilter(JsonParser.parseString(filter.replace('\'', '"'))).truth(new Expression.Scope(10, ROAD));
	}

	@Test
	void functionsWithStops() {
		assertEquals(1.0, value("{'stops':[[6,1],[10,5]]}", 3));
		assertEquals(3.0, value("{'stops':[[6,1],[10,5]]}", 8));
		assertEquals(5.0, value("{'stops':[[6,1],[10,5]]}", 20));
		assertEquals(2.0, value("{'base':2,'stops':[[0,1],[2,4]]}", 1));
		assertEquals("point", value("{'stops':[[10,'point'],[11,'line']]}", 10.5));
		assertEquals(0x80800080, ((StyleColor) value("{'stops':[[0,'rgba(255,0,0,.5)'],[2,'rgba(0,0,255,.5)']]}", 1)).argb(1));
	}

	@Test
	void expressions() {
		assertEquals(15.0, value("['interpolate',['linear'],['get','rank'],1,20,5,10]", 0));
		assertEquals("96", value("['slice',['get','ref'],2]", 0));
		assertEquals(true, value("['==',['slice',['get','ref'],0,2],'B ']", 0));
		assertEquals(true, value("['in','B ',['get','ref']]", 0));
		assertEquals("yes", value("['match',['get','class'],['primary','trunk'],'yes','no']", 0));
		assertEquals("b", value("['step',['zoom'],'a',5,'b',8,'c']", 7));
		assertEquals(7.0, value("['coalesce',['get','nothing'],['to-number','7']]", 0));
		assertEquals("LineString", value("['geometry-type']", 0));
		assertEquals(5.0, value("['let','x',['+',1,1],['+',['var','x'],['get','rank']]]", 0));
		assertNull(value("['get','nothing']", 0));
		assertThrows(Expression.Unsupported.class, () -> value("['+',['within',1],1]", 0));
	}

	@Test
	void textsWithTokens() {
		Expression text = Expression.compileText(JsonParser.parseString("\"{name:latin} {name:nonlatin}{rank}\""));
		assertEquals("Hauptstraße 3", text.text(new Expression.Scope(0, ROAD)));
	}

	@Test
	void olderFiltersNextToExpressions() {
		assertTrue(matches("['all',['==','$type','LineString'],['in','class','trunk','primary'],['has','ref']]"));
		assertTrue(matches("['all',['match',['get','class'],['primary'],true,false],['==','ramp',true],['<=','rank',3]]"));
		assertFalse(matches("['!in','class','primary']"));
		assertFalse(matches("['any',['!has','ref'],['==','class','path']]"));
		assertTrue(matches("['none',['==','class','path']]"));
		assertTrue(matches("['!=','nothing',1]"));
		assertTrue(matches("['all']"));
	}

	@Test
	void colors() {
		assertEquals(0xFFAABBCC, StyleColor.parse("#abc").argb(1));
		assertEquals(0x4A454454, StyleColor.parse("rgba(69, 68, 84, 0.29)").argb(1));
		assertEquals(0xFF00FF00, StyleColor.parse("hsl(120, 100%, 50%)").argb(1));
		assertNull(StyleColor.parse("line"));
		assertNull(StyleColor.parse("#12"));
	}
}
