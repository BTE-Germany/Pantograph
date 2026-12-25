package com.alpsbte.pantograph.bteg;

import java.util.List;

/**
 * Everything the website tells about a region. Texts are null if there are none.
 *
 * @param area     in square metres
 * @param creator  name of the player who created it
 * @param builders names of the others who build there
 * @param canEdit  whether the player who asked may change it; see {@link Regions#mayEdit} for those of buildtheearth.net
 * @param team     name of the build team it belongs to, if that isn't BTE Germany
 * @param ownerId  of the one who created it, at buildtheearth.net
 */
public record RegionDetails(Region region, String state, String address, double area, int buildings, String description, String creator,
		List<String> builders, boolean canEdit, String team, String ownerId) {}
