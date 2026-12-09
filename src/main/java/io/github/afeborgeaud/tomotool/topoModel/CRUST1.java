package io.github.afeborgeaud.tomotool.topoModel;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import io.github.kensuke1984.kibrary.util.MathAid;
import io.github.kensuke1984.kibrary.util.earth.HorizontalPosition;

/**
 * Crustal model CRUST1.0 (Laske et al., 2013).
 * <p>
 * The model is defined in 1x1 degree cells.
 * Each cell has 8 layers (water, ice, 3 sediment layers, and 3 crystalline crust layers),
 * and the values just below the Moho are given as the 9th layer.
 * Values are constant within each layer of each cell; no interpolation is done.
 * <p>
 * The input directory must contain crust1.bnds, crust1.vp, and crust1.vs, as distributed with the model.
 * <p>
 * Depths in this class are measured from sea level, positive downward.
 * The water layer is regarded as not existing:
 * at depths within the water layer, or above the top of the model, the values of the uppermost solid layer are returned.
 * Layers with zero thickness or non-positive velocity are skipped in the same way.
 *
 * @since 2026/12/9
 * @author AI by otsuru
 */
public class CRUST1 {

    private static final int N_LATITUDE = 180;
    private static final int N_LONGITUDE = 360;
    /**
     * Number of values in each cell: 8 layers and the values below the Moho.
     */
    private static final int N_LAYER = 9;
    private static final int WATER_LAYER = 0;
    private static final int MANTLE_LAYER = N_LAYER - 1;

    /**
     * Elevation [km] of the top of each layer, positive upward. [latitude index][longitude index][layer]
     */
    private final double[][][] boundaries;
    /**
     * P-wave velocity [km/s] of each layer. [latitude index][longitude index][layer]
     */
    private final double[][][] vps;
    /**
     * S-wave velocity [km/s] of each layer. [latitude index][longitude index][layer]
     */
    private final double[][][] vss;

    /**
     * @param directoryPath (Path) Directory containing crust1.bnds, crust1.vp, and crust1.vs.
     * @throws IOException
     * @since 2026/12/9
     * @author AI by otsuru
     */
    public CRUST1(Path directoryPath) throws IOException {
        System.err.println("Loading CRUST1.0 from " + directoryPath);
        boundaries = readFile(directoryPath.resolve("crust1.bnds"));
        vps = readFile(directoryPath.resolve("crust1.vp"));
        vss = readFile(directoryPath.resolve("crust1.vs"));
    }

    private static double[][][] readFile(Path path) throws IOException {
        double[][][] values = new double[N_LATITUDE][N_LONGITUDE][N_LAYER];
        try (BufferedReader reader = Files.newBufferedReader(path)) {
            // The model starts at 89.5N and 179.5W, and longitudes are the inner loop.
            for (int iLat = 0; iLat < N_LATITUDE; iLat++) {
                for (int iLon = 0; iLon < N_LONGITUDE; iLon++) {
                    String line = reader.readLine();
                    if (line == null) throw new IOException("Unexpected end of file: " + path);
                    String[] parts = line.trim().split("\\s+");
                    if (parts.length != N_LAYER) throw new IOException("Unexpected number of values in " + path + ": " + line);
                    for (int k = 0; k < N_LAYER; k++) {
                        values[iLat][iLon][k] = Double.parseDouble(parts[k]);
                    }
                }
            }
        }
        return values;
    }

    /**
     * Get the elevation of the surface (top of water or topography) of the cell containing the position.
     * For oceanic cells, this is 0 (sea level).
     * @param position ({@link HorizontalPosition}) Position.
     * @return (double) Elevation [km], positive upward.
     * @since 2026/12/9
     * @author AI by otsuru
     */
    public double getElevation(HorizontalPosition position) {
        return boundaries[latitudeIndexFor(position.getLatitude())][longitudeIndexFor(position.getLongitude())][0];
    }

    /**
     * Get the depth of the Moho of the cell containing the position.
     * @param position ({@link HorizontalPosition}) Position.
     * @return (double) Depth [km] of the Moho from sea level, positive downward.
     * @since 2026/12/9
     * @author AI by otsuru
     */
    public double getMohoDepth(HorizontalPosition position) {
        return -boundaries[latitudeIndexFor(position.getLatitude())][longitudeIndexFor(position.getLongitude())][MANTLE_LAYER];
    }

    /**
     * Get the P-wave velocity at a position.
     * For depths below the Moho, the value just below the Moho is returned.
     * @param position ({@link HorizontalPosition}) Position.
     * @param depth (double) Depth [km] from sea level, positive downward.
     * @return (double) P-wave velocity [km/s].
     * @since 2026/12/9
     * @author AI by otsuru
     */
    public double getVp(HorizontalPosition position, double depth) {
        return findValue(vps, position, depth);
    }

    /**
     * Get the S-wave velocity at a position.
     * For depths below the Moho, the value just below the Moho is returned.
     * @param position ({@link HorizontalPosition}) Position.
     * @param depth (double) Depth [km] from sea level, positive downward.
     * @return (double) S-wave velocity [km/s].
     * @since 2026/12/9
     * @author AI by otsuru
     */
    public double getVs(HorizontalPosition position, double depth) {
        return findValue(vss, position, depth);
    }

    private double findValue(double[][][] values, HorizontalPosition position, double depth) {
        int iLat = latitudeIndexFor(position.getLatitude());
        int iLon = longitudeIndexFor(position.getLongitude());
        double[] tops = boundaries[iLat][iLon];

        // find the layer whose bottom (= top of the next layer) is deeper than the depth
        int layer = MANTLE_LAYER;
        for (int k = 0; k < MANTLE_LAYER; k++) {
            if (depth < -tops[k + 1]) {
                layer = k;
                break;
            }
        }
        // skip water, layers with zero thickness, and layers with undefined (non-positive) values
        while (layer < MANTLE_LAYER
                && (layer == WATER_LAYER || tops[layer] == tops[layer + 1] || values[iLat][iLon][layer] <= 0.)) {
            layer++;
        }
        return values[iLat][iLon][layer];
    }

    private static int latitudeIndexFor(double latitude) {
        // index 0 is the cell of [89:90]
        int iLat = (int) MathAid.floor(90. - latitude);
        return Math.max(0, Math.min(N_LATITUDE - 1, iLat));
    }

    private static int longitudeIndexFor(double longitude) {
        // index 0 is the cell of [-180:-179]
        double lon = longitude;
        if (lon >= 180.) lon -= 360.;
        if (lon < -180.) lon += 360.;
        int iLon = (int) MathAid.floor(lon + 180.);
        return Math.max(0, Math.min(N_LONGITUDE - 1, iLon));
    }

}
