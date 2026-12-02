# Atlas analyst workspace

The project's React interface uses a desktop-style Atlas workspace: a persistent navigation rail, scene explorer, investigation workspace, evaluation tools, and standing watches. The browser application preserves the existing Spring Boot and Python inference pipeline.

## Run

Use Node.js 22 LTS or newer and the existing backend on port 8080:

```sh
npm ci
npm run dev
```

Open the local URL printed by Vite. API requests under `/api` are proxied to `http://localhost:8080`. The interface can be explored when services are offline; analysis and persistence require the backend and its dependencies.

```sh
npm test
npm run lint
npm run build
npm run preview -- --port 4173
```

## Workspace

- **Scene explorer:** upload up to three GeoTIFF/ZIP scenes, use EuroSAT samples, configure hybrid retrieval, or search imagery using GeoRSCLIP text descriptions. Advanced model weights are available in a disclosure panel.
- **Investigations:** manage source evidence, hypotheses, assessments, and traceable exports.
- **Evaluation:** run retrieval benchmarks and inspect measurements.
- **Standing watches:** save geographic areas for later review; automatic alert delivery is not connected.

Analysis session tabs remain available while uploads run. Navigation does not unmount the upload pipeline. The theme picker supports light, dark, and system appearance; the choice is stored locally and system mode follows OS appearance changes. Small screens use a compact navigation header and stacked panels.

EuroSAT sample map coordinates remain explicitly labeled synthetic. The contour illustration is a concept view, not geospatial evidence. Retrieval candidates must be verified against source material before drawing conclusions.

## Authenticated backend

For a local proxy, start Vite with `ATLAS_PROXY_API_KEY` and a relative `VITE_API_URL` of `/api/v1/intelligence`. For the static Compose frontend, enter the backend key in Atlas when prompted. Atlas retains it in the browser tab's session and sends it only to the configured API. Use `ATLAS_API_PROXY_TARGET` to set the local backend origin. Shared deployments need user authentication before exposing the workspace to other users.

See [Architecture](../ARCHITECTURE.md) and the [security runbook](../docs/SECURITY_RUNBOOK.md) for service contracts and deployment settings.
