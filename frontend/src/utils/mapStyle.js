export const MOSAIC_YEARS = ['2018', '2019', '2020', '2021', '2022', '2023', '2024', '2025'];

const ESRI_SOURCE = {
  type: 'raster',
  tiles: ['https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}'],
  tileSize: 256,
  maxzoom: 20,
  attribution: 'Esri, Maxar, Earthstar Geographics',
};

export function getBasemapStyle(year = null, sourceId = 'base-satellite') {
  const source = year ? {
    type: 'raster',
    tiles: [`https://tiles.maps.eox.at/wmts/1.0.0/s2cloudless-${year}_3857/default/g/{z}/{y}/{x}.jpg`],
    tileSize: 256,
    maxzoom: 14,
    attribution: `<a href="https://maps.eox.at/" target="_blank" rel="noopener">EOX</a> · Modified Copernicus Sentinel data ${year}`,
  } : ESRI_SOURCE;
  return {
    version: 8,
    sources: { [sourceId]: source },
    layers: [
      { id: 'map-background', type: 'background', paint: { 'background-color': '#162823' } },
      { id: sourceId, type: 'raster', source: sourceId, paint: { 'raster-fade-duration': 220 } },
    ],
  };
}

export const SATELLITE_STYLE = getBasemapStyle();
