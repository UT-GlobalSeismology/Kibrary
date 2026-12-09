package io.github.afeborgeaud.tomotool.topoModel;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;

import io.github.kensuke1984.kibrary.util.earth.FullPosition;
import io.github.kensuke1984.kibrary.util.earth.HorizontalPosition;
import io.github.kensuke1984.kibrary.util.earth.PolynomialStructure_old;
import ucar.ma2.Array;
import ucar.nc2.NetcdfFile;
import ucar.nc2.Variable;

/**
 * Global 3D model REVEAL (Thrastarson et al., 2024, BSSA), read from the netCDF file distributed as its supplement.
 * <p>
 * The file gives absolute velocities (vsv, vsh, vpv) on a grid of depth, latitude, and longitude.
 * Values are trilinearly interpolated.
 * The crust of REVEAL is included.
 * <p>
 * Since REVEAL is given in absolute velocities, transversely isotropic PREM is used as the reference 1D model:
 * the perturbation is computed as (velocity of REVEAL) / (velocity of PREM) - 1.
 * For S waves, Vsh is used (i.e. SH waves are assumed), and the reference is Vsh of PREM.
 * For P waves, the variable vpv of the file is used, and the reference is Vph of PREM.
 *
 * @since 2026/12/9
 * @author AI by otsuru
 */
public class REVEAL implements Seismic3Dmodel {

    private static final double EARTH_RADIUS = 6371.;
    private static final double MISSING_VALUE = 99999.;
    private static final PolynomialStructure_old REFERENCE_STRUCTURE = PolynomialStructure_old.PREM;

    /**
     * Depths [km] of the grid, in ascending order.
     */
    private final double[] depths;
    /**
     * Latitudes [deg] of the grid, in ascending order.
     */
    private final double[] latitudes;
    /**
     * Longitudes [deg] of the grid, in ascending order.
     */
    private final double[] longitudes;
    /**
     * Vsh [km/s], ordered as [depth][latitude][longitude] in a 1D array.
     */
    private final float[] vshs;
    /**
     * Vp [km/s], ordered as [depth][latitude][longitude] in a 1D array.
     */
    private final float[] vps;

    private double rmin = 0.;
    private double rmax = EARTH_RADIUS;

    /**
     * @param modelPath (Path) netCDF file of REVEAL.
     * @throws IOException
     * @since 2026/12/9
     * @author AI by otsuru
     */
    public REVEAL(Path modelPath) throws IOException {
        System.err.println("Loading model REVEAL from " + modelPath);
        NetcdfFile ncfile = NetcdfFile.open(modelPath.toString());
        try {
            depths = readAxis(ncfile, "depth");
            latitudes = readAxis(ncfile, "latitude");
            longitudes = readAxis(ncfile, "longitude");
            vshs = readGrid(ncfile, "vsh");
            vps = readGrid(ncfile, "vpv");
        } finally {
            ncfile.close();
        }
    }

    private static Variable findVariable(NetcdfFile ncfile, String name) throws IOException {
        Variable variable = ncfile.findVariable(name);
        if (variable == null) throw new IOException("Variable " + name + " not found in " + ncfile.getLocation());
        return variable;
    }

    private static double[] readAxis(NetcdfFile ncfile, String name) throws IOException {
        double[] axis = (double[]) findVariable(ncfile, name).read().get1DJavaArray(double.class);
        for (int i = 0; i < axis.length - 1; i++) {
            if (axis[i] >= axis[i + 1]) throw new IOException("Values of " + name + " must be in ascending order.");
        }
        return axis;
    }

    private float[] readGrid(NetcdfFile ncfile, String name) throws IOException {
        Variable variable = findVariable(ncfile, name);
        int[] shape = variable.getShape();
        if (shape.length != 3 || shape[0] != depths.length || shape[1] != latitudes.length || shape[2] != longitudes.length)
            throw new IOException("Unexpected shape of " + name + ": " + Arrays.toString(shape));
        Array array = variable.read();
        float[] values = (float[]) array.get1DJavaArray(float.class);
        for (float value : values) {
            if (Float.isNaN(value) || value >= MISSING_VALUE) throw new IOException("Missing values in " + name + " are not supported.");
        }
        return values;
    }

    /**
     * Trilinearly interpolate a grid.
     * Positions outside the grid are clamped to its edges.
     */
    private double interpolate(float[] values, double depth, double latitude, double longitude) {
        int iDep = lowerIndexFor(depths, depth);
        int iLat = lowerIndexFor(latitudes, latitude);
        int iLon = lowerIndexFor(longitudes, longitude);
        double wDep = weightFor(depths, iDep, depth);
        double wLat = weightFor(latitudes, iLat, latitude);
        double wLon = weightFor(longitudes, iLon, longitude);

        double value = 0.;
        for (int dDep = 0; dDep <= 1; dDep++) {
            for (int dLat = 0; dLat <= 1; dLat++) {
                for (int dLon = 0; dLon <= 1; dLon++) {
                    double weight = (dDep == 0 ? 1. - wDep : wDep) * (dLat == 0 ? 1. - wLat : wLat) * (dLon == 0 ? 1. - wLon : wLon);
                    if (weight == 0.) continue;
                    int index = ((iDep + dDep) * latitudes.length + (iLat + dLat)) * longitudes.length + (iLon + dLon);
                    value += weight * values[index];
                }
            }
        }
        return value;
    }

    /**
     * @return (int) Index i such that axis[i] {@literal <=} value {@literal <=} axis[i+1], clamped to [0:axis.length-2].
     */
    private static int lowerIndexFor(double[] axis, double value) {
        int index = Arrays.binarySearch(axis, value);
        if (index < 0) index = -index - 2;
        return Math.max(0, Math.min(axis.length - 2, index));
    }

    /**
     * @return (double) Weight of axis[index+1] for linear interpolation, clamped to [0:1].
     */
    private static double weightFor(double[] axis, int index, double value) {
        double weight = (value - axis[index]) / (axis[index + 1] - axis[index]);
        return Math.max(0., Math.min(1., weight));
    }

    private static double clampRadius(double radius) {
        return Math.max(0., Math.min(EARTH_RADIUS, radius));
    }

    /**
     * Get the Vsh of REVEAL at a position.
     * @param loc ({@link FullPosition}) Position.
     * @return (double) Vsh [km/s].
     * @since 2026/12/9
     * @author AI by otsuru
     */
    public double getVshAt(FullPosition loc) {
        return interpolate(vshs, EARTH_RADIUS - clampRadius(loc.getR()), loc.getLatitude(), loc.getLongitude());
    }

    /**
     * Get the Vp of REVEAL at a position.
     * @param loc ({@link FullPosition}) Position.
     * @return (double) Vp [km/s].
     * @since 2026/12/9
     * @author AI by otsuru
     */
    public double getVpAt(FullPosition loc) {
        return interpolate(vps, EARTH_RADIUS - clampRadius(loc.getR()), loc.getLatitude(), loc.getLongitude());
    }

    /**
     * REVEAL does not include CMB topography.
     * @return (double) 0.
     */
    @Override
    public double getCMBElevation(HorizontalPosition position) {
        return 0.;
    }

    @Override
    public void writeCMBElevationMap(Path outpath, StandardOpenOption... options) throws IOException {
        throw new UnsupportedOperationException("REVEAL does not include CMB topography.");
    }

    @Override
    public double getdlnVp(FullPosition loc) {
        if (loc.getR() < rmin || loc.getR() > rmax)
            return 0.;
        double reference = getVp(loc.getR());
        // the reference can be 0 (e.g. Vs in the outer core)
        if (reference <= 0.)
            return 0.;
        return getVpAt(loc) / reference - 1.;
    }

    @Override
    public double getdlnVs(FullPosition loc) {
        if (loc.getR() < rmin || loc.getR() > rmax)
            return 0.;
        double reference = getVs(loc.getR());
        // the reference can be 0 (e.g. Vs in the outer core)
        if (reference <= 0.)
            return 0.;
        return getVshAt(loc) / reference - 1.;
    }

    /**
     * @return (double) Vsh [km/s] of transversely isotropic PREM.
     */
    @Override
    public double getVs(double radius) {
        return REFERENCE_STRUCTURE.getVshAt(clampRadius(radius));
    }

    /**
     * @return (double) Vph [km/s] of transversely isotropic PREM.
     */
    @Override
    public double getVp(double radius) {
        return REFERENCE_STRUCTURE.getVphAt(clampRadius(radius));
    }

    @Override
    public void setTruncationRange(double rmin, double rmax) {
        System.err.println("Set effective range to " + rmin + " " + rmax);
        this.rmin = rmin;
        this.rmax = rmax;
    }

    /**
     * Output the perturbation of Vsh [%] at a radius on the grid, as lines of "longitude latitude depth dlnVs".
     */
    @Override
    public void outputLayer(Path outputpath, double r) throws IOException {
        try (PrintWriter pw = new PrintWriter(outputpath.toFile())) {
            for (double latitude : latitudes) {
                for (double longitude : longitudes) {
                    FullPosition loc = new FullPosition(latitude, longitude, r);
                    pw.printf("%.3f %.3f %.3f %.3f\n", longitude, latitude, EARTH_RADIUS - r, getdlnVs(loc) * 100);
                }
            }
        }
    }

    @Override
    public String getName() {
        return "REVEAL";
    }

    /**
     * Nothing is done, since the model is already given on a grid.
     */
    @Override
    public void initVelocityGrid() {
    }

}
