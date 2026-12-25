<!--suppress HtmlDeprecatedAttribute -->

<p align="center">
    <img src="docs/logo/pantograph_preview_24x.png" alt="logo" width="160" height="160">
</p>

<h1 align="center">Pantograph – BTE Germany Edition</h1>
<p align="center">
The real-world map for building Germany in Minecraft: German maps and aerial images, BTE Germany's regions, and WorldEdit right on the map
</p>

This is [BTE Germany](https://bte-germany.de)'s version of [Pantograph](https://github.com/AlpsBTE/Pantograph) by AlpsBTE, a Minecraft Fabric mod that adds a map and minimap showing your real world position on BuildTheEarth servers.
It has everything the original has, made for Germany instead of the Alps, and connected to the [BTE Germany map](https://map.bte-germany.de).

![Berlin with BTE Germany's regions on the map](docs/images/bteg-regions.png)

## New in the BTE Germany Edition

### BTE Germany's Regions on the Map
Every region of the BTE Germany map shows up in the game: finished ones in green, those in progress in orange, plots in blue and events in red.
They are drawn on the full map, on the minimap and on the map in your browser, and stay up to date while you play.
Point at a region to see its city and status, or click it for its state, area, number of buildings, who built it, its description, and buttons to teleport there or open it on the website.

![Minimap with regions](docs/images/bteg-minimap.png)

Outside of Germany you see the regions of all the other build teams, from [buildtheearth.net](https://buildtheearth.net/map). You can turn them off in the sidebar, under **BTE Germany**.

### Create and Edit Regions in the Game
Log in with your BTE Germany account and manage your regions without leaving Minecraft:

- **Draw** a new region on the map, corner by corner
- **Turn your WorldEdit selection into a region** with one click
- **Edit the outline**: drag corners, add new ones in the middle of an edge, remove them with a right click
- **Snap** to the corners of neighbouring regions, so there are no gaps (hold Shift to turn it off)
- **Undo** every step, and get a warning if an outline crosses itself or overlaps a trial plot
- **Mark as finished**, write a description, or delete a region
- **Outside of Germany**, your regions go to buildtheearth.net, for the build team you choose. Your BTE Germany account needs to be connected to BuildTheEarth for that

![A region's details, and changing its outline](docs/images/bteg-edit.png)

The login opens in your browser at BTE Germany's Keycloak, so the mod never sees your password. You stay logged in until you log out.

### Maps Made for Germany
| Layer | What it shows |
| --- | --- |
| **Map Germany** | The official map of the federal and state survey offices, [basemap.de](https://basemap.de) |
| **Orthophoto Germany** | Aerial images from the survey offices of **all 16 federal states**, joined into one seamless layer along the state borders |
| **BTE Germany Dark**, **BTE Germany Mono**, **BTE Light** | Vector maps in BTE Germany's own styles, from [tiles.dachstein.cloud](https://tiles.dachstein.cloud) |
| **OpenStreetMap**, **Satellite** | Worldwide, as before |

![The same place on four layers](docs/images/bteg-layers.png)

The Austrian, Swiss and Liechtenstein layers of the original are not included.

### Vector Maps and Smooth Zooming
The mod draws vector maps itself, so streets and labels are sharp at every zoom level and on every screen.
Zooming glides instead of jumping, and one level of detail fades into the next without holes while new tiles load. This works on every layer, in the game and in the browser.

You can add your own vector map to `config/pantograph.json` with the URL of its MapLibre style:

```json
"customLayers": [
  {"id": "my-map", "name": "My map", "style": "https://example.org/styles/my-map/style.json", "attribution": "© OpenStreetMap contributors"}
]
```

## Everything Else on the Map
You can teleport, see other players and switch between map types like satellite images.
You can also make WorldEdit selections and run commands directly on the map, without having to look up a position in the browser and use /tpll first.
This makes it quick to sketch things on the ground, like street markings.

![The map open with Orthophoto and a WorldEdit selection](docs/images/map-selection.png)

WorldEdit patterns and commands can be saved in the WorldEdit panel on the map.
Your favourite commands also show up in the right click menu.

![The map open](docs/images/map-command.png)

If you have a second screen, you can also open the map in your browser with the button on the map.

- Show street maps and satellite images in Minecraft, as a minimap or full screen
- See where other players are in the real world, and how high up
- Teleport to any point on the map
- Set, move and clear your WorldEdit selection on the map
- Save your favourite WorldEdit commands and patterns, and run them from the map
- Show a block and chunk grid on the map
- Show your JourneyMap map on top of the real world map
- Show a compass below the minimap that points to the real north
- Open the map in your browser
- Teleport and set WorldEdit positions from Google Maps
- Sync your position and camera with Google Street View

## Browser Extension
The optional browser extension lets you teleport and set your pos1/pos2 directly on Google Maps, swisstopo, geoland.at and map.geo.llv.li.

- **Chrome**: [Chrome Web Store](https://chromewebstore.google.com/detail/mnamioapbejcpnjldaealmmkmglkmkfn)
- **Firefox**: still being reviewed, coming soon

![Google Maps with the extension](docs/images/extension-gmaps.png)
![Swisstopo with the extension](docs/images/extension-swisstopo.png)
![Geodatenportal Liechtenstein with the extension](docs/images/extension-geodatenportal-li.png)

It can also sync your ingame position and camera with Google Street View.

![Google Street View and Minecraft side by side](docs/images/extension-street-view-sync.png)

## Install
1. Create a Minecraft Fabric instance for 26.3 (Fabric Loader 0.19.5 or newer, Java 25)
2. Download [Fabric API](https://modrinth.com/mod/fabric-api) for 26.3 and put it in your mods folder
3. Download `pantograph-<version>.jar` from the [releases page](https://github.com/BTE-Germany/Pantograph/releases) and put it in your mods folder
4. Join a BuildTheEarth server and press N to open the map (you can change the key in the controls)
5. To create and edit regions, press the regions button on the map and choose **Log in**

Remove the original Pantograph first: both use the same mod ID, so only one of them can be installed.

Optionally, install [JourneyMap](https://modrinth.com/mod/journeymap) to show JourneyMap's map of the world on top of the real-world one.

## Server Side
Some features, like the WorldEdit selections, only work if the server has the Pantograph plugin installed.
Server owners can download `pantograph-plugin-<version>.jar` from the [releases page](https://github.com/BTE-Germany/Pantograph/releases) and put it in the plugins folder of their Paper server.
Showing and editing regions doesn't need the plugin.

## Development
`./gradlew build` (Java 25) builds the mod to `mod/build/libs` and the plugin to `plugin/build/libs`.
`./gradlew :mod:runClientGameTest` tests the mod in a real Minecraft client.

GitHub Actions builds and tests every push and pull request. To publish a release:

1. Set `mod_version` in `gradle.properties` and `version` in `extension/manifest.json`, and add a section for the version to `CHANGELOG.md`
2. Push a tag with the same version, e.g. `git tag v1.2.0 && git push origin v1.2.0`

The regions come from the API of the [BTE Germany map](https://github.com/BTE-Germany/map) (`/api/mod`), those outside of Germany from the API of [buildtheearth.net](https://github.com/BuildTheEarth/web).

To change regions there, the mod asks Keycloak for the player's BuildTheEarth token (`/broker/buildtheearth/token`). Keycloak hands it out if:
- the identity provider `buildtheearth` has **Store tokens** on
- players have the role `read-token` of the client `broker`, and the client `pantograph` has it in its tokens
- in Keycloak versions after 26.8, the client `pantograph` is allowed to retrieve external tokens of `buildtheearth`

To use another instance, press Ctrl+Shift+D on the map: this opens the debug settings, with the addresses of the website, Keycloak, buildtheearth.net and the vector tile server.

The sources and licenses of all maps are in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

## About the Name
A pantograph is a mechanical tool for copying drawings, just like you are copying the real world into Minecraft.
Pantograph was created by [AlpsBTE](https://github.com/AlpsBTE/Pantograph). Thank you!
