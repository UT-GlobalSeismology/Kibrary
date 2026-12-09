package io.github.afeborgeaud.tomotool.topoModel;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

import io.github.kensuke1984.kibrary.util.earth.FullPosition;
import io.github.kensuke1984.kibrary.util.earth.HorizontalPosition;

/**
 * 3D model that combines a crustal model {@link CRUST1} with a 3D model of the mantle.
 * <p>
 * Above the Moho of {@link CRUST1}, the velocity of {@link CRUST1} is used.
 * Below it, the mantle model is used as it is.
 * The reference 1D velocity is that of the mantle model,
 * and the perturbation in the crust is computed as (velocity of {@link CRUST1}) / (reference velocity) - 1.
 * <p>
 * Since the perturbation in the crust can be large (sometimes exceeding 50% in sediments),
 * travel times should be computed using the exact perturbation (not the first-order approximation)
 * when this model is used.
 * <p>
 * Note that the mantle model may have been constructed together with its own crustal model,
 * so replacing the crust with {@link CRUST1} may not be fully consistent with the uppermost mantle of the mantle model.
 *
 * @since 2026/12/9
 * @author AI by otsuru
 */
public class CrustCombinedModel implements Seismic3Dmodel {

    private static final double EARTH_RADIUS = 6371.;

    private final Seismic3Dmodel mantleModel;
    private final CRUST1 crustModel;

    private double rmin = 0.;
    private double rmax = EARTH_RADIUS;

    /**
     * @param mantleModel ({@link Seismic3Dmodel}) 3D model of the mantle.
     * @param crustModel ({@link CRUST1}) Crustal model.
     * @since 2026/12/9
     * @author AI by otsuru
     */
    public CrustCombinedModel(Seismic3Dmodel mantleModel, CRUST1 crustModel) {
        this.mantleModel = mantleModel;
        this.crustModel = crustModel;
    }

    /**
     * @param loc ({@link FullPosition}) Position.
     * @return (boolean) Whether the position is above the Moho of {@link CRUST1}.
     */
    private boolean isInCrust(FullPosition loc) {
        return EARTH_RADIUS - loc.getR() < crustModel.getMohoDepth(loc);
    }

    @Override
    public double getCMBElevation(HorizontalPosition position) {
        return mantleModel.getCMBElevation(position);
    }

    @Override
    public void writeCMBElevationMap(Path outpath, StandardOpenOption... options) throws IOException {
        mantleModel.writeCMBElevationMap(outpath, options);
    }

    @Override
    public double getdlnVp(FullPosition loc) {
        if (loc.getR() < rmin || loc.getR() > rmax)
            return 0.;
        if (isInCrust(loc))
            return crustModel.getVp(loc, EARTH_RADIUS - loc.getR()) / getVp(loc.getR()) - 1.;
        else
            return mantleModel.getdlnVp(loc);
    }

    @Override
    public double getdlnVs(FullPosition loc) {
        if (loc.getR() < rmin || loc.getR() > rmax)
            return 0.;
        if (isInCrust(loc))
            return crustModel.getVs(loc, EARTH_RADIUS - loc.getR()) / getVs(loc.getR()) - 1.;
        else
            return mantleModel.getdlnVs(loc);
    }

    @Override
    public double getVs(double radius) {
        return mantleModel.getVs(radius);
    }

    @Override
    public double getVp(double radius) {
        return mantleModel.getVp(radius);
    }

    /**
     * Set the range of radius in which the perturbation is effective, for both the crust and the mantle.
     */
    @Override
    public void setTruncationRange(double rmin, double rmax) {
        this.rmin = rmin;
        this.rmax = rmax;
        mantleModel.setTruncationRange(rmin, rmax);
    }

    /**
     * Output a layer of the mantle model. The crustal model is not considered.
     */
    @Override
    public void outputLayer(Path outputpath, double r) throws IOException {
        mantleModel.outputLayer(outputpath, r);
    }

    @Override
    public String getName() {
        return mantleModel.getName() + "+CRUST1.0";
    }

    @Override
    public void initVelocityGrid() {
        mantleModel.initVelocityGrid();
    }

}
