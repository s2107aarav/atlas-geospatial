/**
 * Lightweight WGS84 to UTM & MGRS (Military Grid Reference System) converter.
 */

const UTM_LAT_ZONES = "CDEFGHJKLMNPQRSTUVWX";

export function latLonToMGRS(lat, lon) {
    if (!Number.isFinite(lat) || !Number.isFinite(lon)) {
        return "INVALID COORDINATES";
    }
    if (lat < -80 || lat > 84 || lon < -180 || lon > 180) {
        return "OUT OF BOUNDS";
    }

    // 1. Determine UTM Zone Number
    let zoneNumber = Math.floor((lon + 180) / 6) + 1;
    if (lat >= 56.0 && lat < 64.0 && lon >= 3.0 && lon < 12.0) zoneNumber = 32;
    // Svalbard special zones
    if (lat >= 72.0 && lat < 84.0) {
        if (lon >= 0.0 && lon < 9.0) zoneNumber = 31;
        else if (lon >= 9.0 && lon < 21.0) zoneNumber = 33;
        else if (lon >= 21.0 && lon < 33.0) zoneNumber = 35;
        else if (lon >= 33.0 && lon < 42.0) zoneNumber = 37;
    }

    // 2. Latitude Zone Letter
    const latIndex = Math.floor((lat + 80) / 8);
    const latLetter = UTM_LAT_ZONES[Math.min(Math.max(latIndex, 0), UTM_LAT_ZONES.length - 1)];

    // 3. Approximate UTM Easting and Northing (WGS84 Ellipsoid)
    const a = 6378137.0; // semi-major axis
    const f = 1 / 298.257223563; // flattening
    const k0 = 0.9996;
    const e2 = 2 * f - f * f;
    const ePrime2 = e2 / (1 - e2);

    const radLat = (lat * Math.PI) / 180.0;
    const radLon = (lon * Math.PI) / 180.0;
    const lonOrigin = (zoneNumber - 1) * 6 - 180 + 3;
    const radLonOrigin = (lonOrigin * Math.PI) / 180.0;

    const N = a / Math.sqrt(1 - e2 * Math.sin(radLat) * Math.sin(radLat));
    const T = Math.tan(radLat) * Math.tan(radLat);
    const C = ePrime2 * Math.cos(radLat) * Math.cos(radLat);
    const A = Math.cos(radLat) * (radLon - radLonOrigin);

    const M = a * ((1 - e2 / 4 - 3 * e2 * e2 / 64 - 5 * e2 * e2 * e2 / 256) * radLat
        - (3 * e2 / 8 + 3 * e2 * e2 / 32 + 45 * e2 * e2 * e2 / 1024) * Math.sin(2 * radLat)
        + (15 * e2 * e2 / 256 + 45 * e2 * e2 * e2 / 1024) * Math.sin(4 * radLat)
        - (35 * e2 * e2 * e2 / 3072) * Math.sin(6 * radLat));

    let easting = k0 * N * (A + (1 - T + C) * Math.pow(A, 3) / 6 + (5 - 18 * T + T * T + 72 * C - 58 * ePrime2) * Math.pow(A, 5) / 120) + 500000.0;
    let northing = k0 * (M + N * Math.tan(radLat) * (A * A / 2 + (5 - T + 9 * C + 4 * C * C) * Math.pow(A, 4) / 24 + (61 - 58 * T + T * T + 600 * C - 330 * ePrime2) * Math.pow(A, 6) / 720));
    if (lat < 0) northing += 10000000.0;

    // 4. 100km Grid Square Identification
    const set = (zoneNumber - 1) % 6;
    const colLetters = ["ABCDEFGH", "JKLMNPQR", "STUVWXYZ"][(set % 3)];
    const rowLetters = (set % 2 === 0) ? "ABCDEFGHJKLMNPQRSTUV" : "FGHJKLMNPQRSTUVABCDE";

    const colIndex = Math.floor(easting / 100000) - 1;
    const rowIndex = Math.floor((northing % 2000000) / 100000);

    const sqCol = colLetters[((colIndex % 8) + 8) % 8] || 'A';
    const sqRow = rowLetters[((rowIndex % 20) + 20) % 20] || 'A';

    // 5. 4-digit Easting/Northing = 10m precision (not 1m, not 100m)
    const e = Math.floor(easting % 100000).toString().padStart(5, '0').substring(0, 4);
    const n = Math.floor(northing % 100000).toString().padStart(5, '0').substring(0, 4);

    return `${zoneNumber}${latLetter} ${sqCol}${sqRow} ${e} ${n}`;
}

export function formatGeodetic(lat, lon) {
    const latHem = lat >= 0 ? 'N' : 'S';
    const lonHem = lon >= 0 ? 'E' : 'W';
    return `${Math.abs(lat).toFixed(5)}° ${latHem}, ${Math.abs(lon).toFixed(5)}° ${lonHem}`;
}
