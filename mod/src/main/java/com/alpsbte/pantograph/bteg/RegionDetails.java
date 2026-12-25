package com.alpsbte.pantograph.bteg;

import java.util.List;

/**
 * Everything the website tells about a region. Texts are null if there are none.
 *
 * @param area     in square metres
 * @param creator  name of the player who created it
 * @param builders names of the others who build there
 * @param canEdit  whether the player who asked may change it
 */
public record RegionDetails(Region region, String state, String address, double area, int buildings, String description, String creator,
		List<String> builders, boolean canEdit) {}
