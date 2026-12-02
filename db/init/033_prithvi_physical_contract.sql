-- 033: Correct the Sentinel-2 source mapping for Prithvi-EO-1.0 physical channels.
--
-- The checkpoint config labels its HLS/Landsat channels B02--B07, but the
-- corresponding Sentinel-2 source channels are B02,B03,B04,B8A,B11,B12.
-- Existing rows are deliberately NOT relabeled: vectors generated from
-- EuroSAT B05--B07 contain red-edge data in the NIR/SWIR slots and must be
-- re-embedded. The response gate refuses that legacy band contract.

ALTER TABLE tactical_terrain
  ALTER COLUMN embedding_version SET DEFAULT '1.1.0-s2-hls6-physical',
  ALTER COLUMN band_configuration SET DEFAULT 'B02,B03,B04,B8A,B11,B12';
