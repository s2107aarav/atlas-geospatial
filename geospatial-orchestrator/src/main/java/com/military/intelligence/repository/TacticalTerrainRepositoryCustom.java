package com.military.intelligence.repository;

import java.util.List;

public interface TacticalTerrainRepositoryCustom {
    List<Object[]> findNearestNeighborsNative(
            String vectorString,
            int topK,
            double threshold,
            String terrainClass,
            String searchMode,
            double queryNdvi,
            double queryNdwi,
            double queryBrightness,
            double vitWeight,
            double ndviWeight,
            double ndwiWeight,
            double brightnessWeight,
            Double minLat,
            Double maxLat,
            Double minLon,
            Double maxLon,
            String embeddingModel,
            String embeddingVersion,
            String modelRevision,
            int embeddingDimension,
            String bandConfiguration,
            String excludeFilename);

    /**
     * text→imagery neighbors over GeoRSCLIP vectors. Revision-pinned:
     * rows from any other model revision are excluded so cosine is never
     * computed across embedding spaces.
     */
    List<Object[]> findTextNeighborsNative(
            String vectorString,
            int topK,
            double threshold,
            String terrainClass,
            String modelRevision);
}
