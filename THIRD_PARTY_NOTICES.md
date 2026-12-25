# Third-party notices

## terracore (BTE projection)

The mod jar bundles the unmodified `terracore-geo` library of
[terracore](https://github.com/BTE-France/terracore), a fork of Terra++ / Terra--.

```
MIT License

Copyright (c) 2020 BuildTheEarth.net

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

## PorkLib

The mod jar bundles the unmodified `binary`, `common` and `unsafe` modules of
[PorkLib](https://github.com/PorkStudios/PorkLib) by DaPorkchop_, which terracore uses. PorkLib is not covered by
Pantograph's MIT license. Its license forbids commercial use:

```
Adapted from the Wizardry License

Copyright (c) 2018-$today.year DaPorkchop_ and contributors

Permission is hereby granted to any persons and/or organizations using this software to copy, modify, merge, publish, and distribute it. Said persons and/or organizations are not allowed to use the software or any derivatives of the work for commercial use or any other means to generate income, nor are they allowed to claim this software as their own.

The persons and/or organizations are also disallowed from sub-licensing and/or trademarking this software without explicit permission from DaPorkchop_.

Any persons and/or organizations using this software must disclose their source code and have it publicly available, include this license, provide sufficient credit to the original authors of the project (IE: DaPorkchop_), as well as provide a link to the original project.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NON INFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
```

## Map tiles

Map tiles are downloaded at runtime from the selected layer's tile server and are not part of this mod. The map
screen always shows the credit of every source on screen.

- **OpenStreetMap**: map data © OpenStreetMap contributors, available under the
  [Open Database License](https://www.openstreetmap.org/copyright). Tiles from the OpenStreetMap Foundation's servers,
  subject to its [tile usage policy](https://operations.osmfoundation.org/policies/tiles/).
- **Sentinel-2 cloudless 2025**: by EOX IT Services GmbH (contains modified Copernicus Sentinel data 2025), released
  under [CC BY-NC-SA 4.0](https://creativecommons.org/licenses/by-nc-sa/4.0/). Commercial use needs a license from
  [EOX](https://cloudless.eox.at).
- **Map Germany (basemap.de Web Raster)**: © GeoBasis-DE / BKG, licensed under
  [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). The map of Germany's federal and state survey offices.
- **BTE Germany Dark, BTE Germany Mono and BTE Light**: styles by BuildTheEarth Germany e.V., drawn by the mod from vector
  tiles of tiles.dachstein.cloud in the [OpenMapTiles](https://openmaptiles.org) schema. © MapTiler,
  © OpenStreetMap contributors. The styles' fonts and icons are downloaded at runtime too.
- **Orthophoto Germany**: the open orthophotos of the 16 states' survey offices, each asked only for its own state. "dl-de" is the
  [Data licence Germany](https://www.govdata.de/dl-de/by-2-0) (by: with attribution, [zero](https://www.govdata.de/dl-de/zero-2-0): without conditions).

  | State | Credit and licence |
  | --- | --- |
  | Baden-Württemberg | LGL-BW, dl-de/by-2-0, [www.lgl-bw.de](https://www.lgl-bw.de) |
  | Bavaria | © Bayerische Vermessungsverwaltung, CC BY 4.0 |
  | Berlin | Geoportal Berlin, dl-de/zero-2-0 |
  | Brandenburg | © GeoBasis-DE/LGB, dl-de/by-2-0 |
  | Bremen | Landesamt GeoInformation Bremen, CC BY 4.0 |
  | Hamburg | Freie und Hansestadt Hamburg, LGV, dl-de/by-2-0 |
  | Hesse | © HVBG Hessen |
  | Mecklenburg-Western Pomerania | © GeoBasis-DE/M-V, CC BY 4.0 |
  | Lower Saxony | LGLN, CC BY 4.0 |
  | North Rhine-Westphalia | Geobasis NRW, dl-de/zero-2-0 |
  | Rhineland-Palatinate | © GeoBasis-DE / LVermGeoRP, dl-de/by-2-0, [www.lvermgeo.rlp.de](https://www.lvermgeo.rlp.de) |
  | Saarland | © GeoBasis DE/LVGL-SL, dl-de/by-2-0 |
  | Saxony | © GeoSN, dl-de/by-2-0 |
  | Saxony-Anhalt | © GeoBasis-DE / LVermGeo ST, dl-de/by-2-0 |
  | Schleswig-Holstein | © GeoBasis-DE/LVermGeo SH, CC BY 4.0 |
  | Thuringia | © GDI-Th, CC BY 4.0 |

## Borders of the German states

`assets/pantograph/geo/german_states.json` in the mod jar is derived from the *Verwaltungsgebiete 1:1 000 000 (VG1000)*:
© GeoBasis-DE / BKG, licensed under [dl-de/by-2-0](https://www.govdata.de/dl-de/by-2-0). Changed: only the states' borders, simplified and
converted to longitude and latitude.
