package com.military.intelligence.repository;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.Query;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public class TacticalTerrainRepositoryCustomImpl implements TacticalTerrainRepositoryCustom {

    @PersistenceContext
    private EntityManager entityManager;

    @Override
    public List<Object[]> findNearestNeighborsNative(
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
            String excludeFilename) {

        StringBuilder sql = new StringBuilder();
        boolean isSpectralOnly = "SPECTRAL_ONLY".equals(searchMode);
        boolean isPrithviOnly = "PRITHVI_ONLY".equals(searchMode) || "VIT_ONLY".equals(searchMode);

        String spectralExpression = "CAST(ARRAY[t.ndvi / 2.0, t.ndwi / 2.0, t.brightness / 10000.0] AS vector(3))";
        sql.append("WITH candidate_ids AS (\n");
        if (!isSpectralOnly) {
            sql.append("(SELECT t.id FROM tactical_terrain t WHERE t.embedding IS NOT NULL\n");
            appendCandidateFilters(sql, excludeFilename, terrainClass, minLat, maxLat, minLon, maxLon);
            sql.append("ORDER BY t.embedding <=> CAST(:vectorString AS vector) LIMIT 300)\n");
        }
        if (!isPrithviOnly) {
            if (!isSpectralOnly) sql.append("UNION\n");
            sql.append("(SELECT t.id FROM tactical_terrain t WHERE 1=1\n");
            appendCandidateFilters(sql, excludeFilename, terrainClass, minLat, maxLat, minLon, maxLon);
            sql.append("ORDER BY ").append(spectralExpression)
                    .append(" <-> CAST(:spectralVector AS vector(3)) LIMIT 300)\n");
        }
        sql.append("), filtered_candidates AS (\n");
        sql.append("SELECT t.filename, t.latitude, t.longitude, t.terrain_class, t.ndvi, t.ndwi, t.brightness, t.target_polygon, ");
        sql.append(isSpectralOnly ? "0.0" : "(1 - (t.embedding <=> CAST(:vectorString AS vector)))");
        sql.append(" AS vitScore, t.embedding_model, t.embedding_version, t.model_revision, t.embedding_dimension, t.band_configuration, t.georef_quality ");
        sql.append("FROM tactical_terrain t JOIN candidate_ids c ON c.id = t.id)\n");

        sql.append("SELECT * FROM (\n");
        sql.append("    SELECT c.filename, c.latitude, c.longitude, c.vitScore,\n");
        sql.append("           c.terrain_class, c.ndvi, c.ndwi, c.brightness,\n");
        sql.append("           (1 - LEAST(ABS(CAST(:queryNdvi AS FLOAT) - c.ndvi) / 2.0, 1.0)) as ndviScore,\n");
        sql.append("           (1 - LEAST(ABS(CAST(:queryNdwi AS FLOAT) - c.ndwi) / 2.0, 1.0)) as ndwiScore,\n");
        sql.append("           (1 - LEAST(ABS(CAST(:queryBrightness AS FLOAT) - c.brightness) / 10000.0, 1.0)) as brightnessScore,\n");
        sql.append("           LEAST(GREATEST(CASE\n");
        sql.append("              WHEN CAST(:searchMode AS VARCHAR) = 'VIT_ONLY' OR CAST(:searchMode AS VARCHAR) = 'PRITHVI_ONLY' THEN c.vitScore\n");
        sql.append("              WHEN CAST(:searchMode AS VARCHAR) = 'SPECTRAL_ONLY' THEN\n");
        sql.append("                 (CAST(:ndviWeight AS FLOAT) * (1 - LEAST(ABS(CAST(:queryNdvi AS FLOAT) - c.ndvi) / 2.0, 1.0)) +\n");
        sql.append("                  CAST(:ndwiWeight AS FLOAT) * (1 - LEAST(ABS(CAST(:queryNdwi AS FLOAT) - c.ndwi) / 2.0, 1.0)) +\n");
        sql.append("                  CAST(:brightnessWeight AS FLOAT) * (1 - LEAST(ABS(CAST(:queryBrightness AS FLOAT) - c.brightness) / 10000.0, 1.0))) /\n");
        sql.append("                 COALESCE(NULLIF((CAST(:ndviWeight AS FLOAT) + CAST(:ndwiWeight AS FLOAT) + CAST(:brightnessWeight AS FLOAT)), 0.0), 1.0)\n");
        sql.append("              ELSE\n");
        sql.append("                 (CAST(:vitWeight AS FLOAT) * c.vitScore +\n");
        sql.append("                  CAST(:ndviWeight AS FLOAT) * (1 - LEAST(ABS(CAST(:queryNdvi AS FLOAT) - c.ndvi) / 2.0, 1.0)) +\n");
        sql.append("                  CAST(:ndwiWeight AS FLOAT) * (1 - LEAST(ABS(CAST(:queryNdwi AS FLOAT) - c.ndwi) / 2.0, 1.0)) +\n");
        sql.append("                  CAST(:brightnessWeight AS FLOAT) * (1 - LEAST(ABS(CAST(:queryBrightness AS FLOAT) - c.brightness) / 10000.0, 1.0)))\n");
        sql.append("           END, 0.0), 1.0) as final_score,\n");
        sql.append("           c.target_polygon,\n");
        sql.append("           c.embedding_model,\n");
        sql.append("           c.embedding_version,\n");
        sql.append("           c.model_revision,\n");
        sql.append("           c.embedding_dimension,\n");
        sql.append("           c.band_configuration,\n");
        sql.append("           c.georef_quality\n");
        sql.append("    FROM filtered_candidates c\n");
        sql.append(") sub\n");
        sql.append("WHERE final_score >= CAST(:threshold AS FLOAT)\n");
        sql.append("ORDER BY final_score DESC\n");
        sql.append("LIMIT :topK");

        Query query = entityManager.createNativeQuery(sql.toString());

        if (!isSpectralOnly) {
            query.setParameter("vectorString", vectorString);
        }
        if (!isPrithviOnly) {
            query.setParameter("spectralVector", "[" + queryNdvi / 2.0 + "," + queryNdwi / 2.0 + "," + queryBrightness / 10000.0 + "]");
        }
        query.setParameter("embeddingModel", embeddingModel);
        query.setParameter("embeddingVersion", embeddingVersion);
        query.setParameter("modelRevision", modelRevision);
        query.setParameter("embeddingDimension", embeddingDimension);
        query.setParameter("bandConfiguration", bandConfiguration);
        if (excludeFilename != null && !excludeFilename.isBlank()) {
            query.setParameter("excludeFilename", excludeFilename);
            String excludeOnly = excludeFilename.contains("/") ? excludeFilename.substring(excludeFilename.lastIndexOf('/') + 1) : excludeFilename;
            excludeOnly = excludeOnly.replaceAll("\\.tiff?$", ".png");
            // Escape LIKE wildcards so excludeFilename=% can't wipe results
            excludeOnly = excludeOnly.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
            query.setParameter("excludeFilenameOnly", excludeOnly);
        }
        if (terrainClass != null) {
            query.setParameter("terrainClass", terrainClass);
        }
        if (minLat != null) query.setParameter("minLat", minLat);
        if (maxLat != null) query.setParameter("maxLat", maxLat);
        if (minLon != null) query.setParameter("minLon", minLon);
        if (maxLon != null) query.setParameter("maxLon", maxLon);

        query.setParameter("queryNdvi", queryNdvi);
        query.setParameter("queryNdwi", queryNdwi);
        query.setParameter("queryBrightness", queryBrightness);
        query.setParameter("searchMode", searchMode);
        query.setParameter("vitWeight", vitWeight);
        query.setParameter("ndviWeight", ndviWeight);
        query.setParameter("ndwiWeight", ndwiWeight);
        query.setParameter("brightnessWeight", brightnessWeight);
        query.setParameter("threshold", threshold);
        query.setParameter("topK", topK);

        return query.getResultList();
    }

    @Override
    public List<Object[]> findTextNeighborsNative(
            String vectorString,
            int topK,
            double threshold,
            String terrainClass,
            String modelRevision) {
        StringBuilder sql = new StringBuilder();
        sql.append("SELECT t.filename, t.latitude, t.longitude, t.terrain_class, t.ndvi, t.ndwi, t.brightness, ");
        sql.append("(1 - (t.remoteclip_vec <=> CAST(:vectorString AS vector))) AS score, ");
        sql.append("t.remoteclip_model, t.remoteclip_revision ");
        sql.append("FROM tactical_terrain t ");
        sql.append("WHERE t.remoteclip_vec IS NOT NULL ");
        sql.append("AND t.remoteclip_revision = :modelRevision ");
        if (terrainClass != null && !terrainClass.isBlank()) {
            sql.append("AND t.terrain_class = :terrainClass ");
        }
        sql.append("AND (1 - (t.remoteclip_vec <=> CAST(:vectorString AS vector))) >= :threshold ");
        // Keep the distance operator visible so pgvector can use the GeoRSCLIP
        // HNSW index instead of ranking every image on every text search.
        sql.append("ORDER BY t.remoteclip_vec <=> CAST(:vectorString AS vector) ASC LIMIT :topK");
        Query query = entityManager.createNativeQuery(sql.toString());
        query.setParameter("vectorString", vectorString);
        query.setParameter("modelRevision", modelRevision);
        if (terrainClass != null && !terrainClass.isBlank()) {
            query.setParameter("terrainClass", terrainClass);
        }
        query.setParameter("threshold", threshold);
        query.setParameter("topK", topK);
        return query.getResultList();
    }

    private void appendCandidateFilters(StringBuilder sql, String excludeFilename, String terrainClass,
            Double minLat, Double maxLat, Double minLon, Double maxLon) {
        appendProvenanceFilters(sql, excludeFilename);
        sql.append(" AND t.latitude IS NOT NULL AND t.longitude IS NOT NULL AND t.ndvi IS NOT NULL AND t.ndwi IS NOT NULL AND t.brightness IS NOT NULL\n");
        if (terrainClass != null) sql.append(" AND t.terrain_class = :terrainClass\n");
        if (minLat != null) sql.append(" AND t.latitude >= :minLat\n");
        if (maxLat != null) sql.append(" AND t.latitude <= :maxLat\n");
        if (minLon != null) sql.append(" AND t.longitude >= :minLon\n");
        if (maxLon != null) sql.append(" AND t.longitude <= :maxLon\n");
    }

    private void appendProvenanceFilters(StringBuilder sql, String excludeFilename) {        sql.append("      AND t.embedding_model = :embeddingModel\n");
        sql.append("      AND t.embedding_version = :embeddingVersion\n");
        sql.append("      AND t.model_revision = :modelRevision\n");
        sql.append("      AND t.embedding_dimension = :embeddingDimension\n");
        sql.append("      AND t.band_configuration = :bandConfiguration\n");
        if (excludeFilename != null && !excludeFilename.isBlank()) {
            sql.append("      AND t.filename <> :excludeFilename\n");
            sql.append("      AND t.filename NOT LIKE '%' || :excludeFilenameOnly ESCAPE '\\'\n");
        }
    }
}
