package io.github.afeborgeaud.tomotool.raytheory;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import io.github.afeborgeaud.tomotool.raytheory.TauPUtils.Ray;
import io.github.afeborgeaud.tomotool.topoModel.CRUST1;
import io.github.afeborgeaud.tomotool.topoModel.Seismic3Dmodel;
import io.github.kensuke1984.kibrary.math.geometry.XYZ;
import io.github.kensuke1984.kibrary.util.MathAid;
import io.github.kensuke1984.kibrary.util.earth.FullPosition;
import io.github.kensuke1984.kibrary.util.earth.HorizontalPosition;
import io.github.kensuke1984.kibrary.util.earth.PolynomialStructure_old;

public class Traveltime {

    private List<RaypathInformation> raypathInformations;

    private String modelName;

    private String phaseList;

    private PolynomialStructure_old structure;

    private Kernel kernel;

    private List<List<TraveltimeData>> measurements;

    private Seismic3Dmodel seismic3Dmodel;

    /**
     *
     */
    private boolean ignoreMantle;

    /**
     *
     */
    private boolean ignoreCMBElevation;

    /**
     * Lower limit of radius [km] of the range in which the effect of mantle velocity is integrated.
     */
    private double lowerRadius = Double.NEGATIVE_INFINITY;

    /**
     * Upper limit of radius [km] of the range in which the effect of mantle velocity is integrated.
     */
    private double upperRadius = Double.POSITIVE_INFINITY;

    /**
     * PREM structure used to compute the travel time in PREM.
     */
    private PolynomialStructure_old premStructure = PolynomialStructure_old.ISO_PREM;

    /**
     * Whether to compute the perturbation exactly, instead of using the first-order approximation.
     */
    private boolean useExactPerturbation = false;

    /**
     * Maximum length [km] of ray segments used in the integration. Not used when it is not positive.
     */
    private double maxSegmentLength = 0.;

    /**
     * Model used to obtain the elevation of observers. Elevation is not considered when this is null.
     */
    private CRUST1 elevationModel = null;

    public Traveltime(List<RaypathInformation> raypathInformations, String modelName, Seismic3Dmodel seismic3Dmodel, String phaseList) {
        this.raypathInformations = raypathInformations;
        this.modelName = modelName;
        this.phaseList = phaseList;
        this.measurements = new ArrayList<>();
        this.ignoreMantle = false;
        this.ignoreCMBElevation = false;
        this.seismic3Dmodel = seismic3Dmodel;

        switch (modelName) {
        case "prem":
            structure = PolynomialStructure_old.ISO_PREM;
            break;
        case "ak135":
            structure = PolynomialStructure_old.AK135;
            break;
        default:
            throw new RuntimeException("Model not implemented yet " + modelName);
        }

        kernel = new Kernel(structure);
    }

    private List<int[]> create_batches(int maxNinBatch) {
        List<int[]> batches = new ArrayList<>();
        int n_raypaths = raypathInformations.size();
        if (maxNinBatch > n_raypaths)
            batches.add(new int[] {0, n_raypaths});
        else {
            int n_batches = n_raypaths / maxNinBatch;
            if (n_batches % maxNinBatch != 0) n_batches += 1;
            for (int i = 0; i < n_batches - 1; i++)
                batches.add(new int[] {i * maxNinBatch, (i+1) * maxNinBatch});
            batches.add(new int[] {(n_batches-1) * maxNinBatch, n_raypaths});
        }
        return batches;
    }

    public void run() {
        measurements.clear();
        if (raypathInformations.size() > 1)
            System.err.println("Computing " + raypathInformations.size() + " raypaths");

        AtomicInteger count = new AtomicInteger();
        TauPUtils taupUtils = new TauPUtils(modelName);
        taupUtils.parsePhasesList(phaseList);
        List<int[]> batches = create_batches((int) (1e5));

        for (RaypathInformation raypathInformation : raypathInformations) {
            taupUtils.setCMTLocation(raypathInformation.getCmtLocation());

            // Compute ray path (also contains scatter points) using TauP
            try {
                taupUtils.calculate(raypathInformation.getObserverPosition());
            } catch (Exception e) {
                System.err.println(e.getMessage());
                continue;
            }

            double distance = raypathInformation.getDistanceDegree();

            List<Ray> rays = taupUtils.getRays();

            double dH = 0.;
            List<TraveltimeData> thisRecordList = new ArrayList<>();
            for (Ray ray : rays) {
                String phaseName = ray.getPhase();

                double[] traveltimes = new double[3];
                boolean addPoint = true;

                List<ScatterPoint> scatterPoints = ray.getScatterPoints();

                if (scatterPoints != null) {
                    // Effect of CMB topo
                    if (!ignoreCMBElevation) {
                        for (ScatterPoint sp : scatterPoints) {
                            dH = seismic3Dmodel.getCMBElevation(sp.getPosition());
                            try {
                                double[] dts = calculate(sp, dH);
                                traveltimes = add(traveltimes, dts);
                            } catch (IllegalArgumentException e) {
                                System.err.println(sp + " " + raypathInformation.getObserverPosition() + " " + raypathInformation.getCmtLocation() + " " + raypathInformation.getDistanceDegree());
                                addPoint = false;
                            }
                        }
                    }
                }

                // Effect of 3-D mantle velocity
                if (!ignoreMantle) {
                  FullPosition[] raypath = ray.getRaypath();
                    if (raypath != null)
                        if (addPoint) {
                            traveltimes = add(traveltimes, calculateV(raypath, phaseName));
                            if (elevationModel != null && upperRadius >= TauPUtils.earth_radius)
                                traveltimes = add(traveltimes, calculateElevationV(raypath, phaseName, raypathInformation.getObserverPosition()));
                        }
                }

                if (addPoint)
                    thisRecordList.add(new TraveltimeData(raypathInformation.getObserver(), raypathInformation.getEventData()
                            , phaseName, scatterPoints, traveltimes));
                else
                    thisRecordList.add(new TraveltimeData(raypathInformation.getObserver(), raypathInformation.getEventData()
                            , phaseName, scatterPoints, new double[] {Double.NaN, Double.NaN, Double.NaN}));
            }
            measurements.add(thisRecordList);

            if (raypathInformations.size() > 1) {
                 int step = Math.max(1, raypathInformations.size() / 10);
                 if (count.incrementAndGet() % step == 0)
                     System.err.print(count.get() * 10 / step + "%...");
            }
//		});
        }
        if (raypathInformations.size() > 1) {
            System.err.println();
            System.err.println("Run finished!");
        }
    }

    public List<List<TraveltimeData>> getMeasurements() {
        return measurements;
    }

    private double[] calculate(ScatterPoint scatterPoint, double dH) throws IllegalArgumentException {
        double[] times = new double[3];
        switch (scatterPoint.getType()) {
        case transmission:
            try {
                times[0] = kernel.transmission(scatterPoint.getRayparameter(), scatterPoint.getWaveType()) * dH;
                return times;
            } catch (IllegalArgumentException e) {
                throw e;
            }
        case reflection_top:
            try {
                times[0] = kernel.topReflection(scatterPoint.getRayparameter(), scatterPoint.getWaveType()) * dH;
                return times;
            } catch (IllegalArgumentException e) {
                throw e;
            }
        case reflection_under:
            try {
                times[0] = kernel.undersideReflection(scatterPoint.getRayparameter()) * dH;
                return times;
            } catch (IllegalArgumentException e) {
                throw e;
            }
        default:
            throw new RuntimeException("Unexpected");
        }
    }

    // [0]: dt [1]: t
    private double[] calculateV(FullPosition[] raypath, String phaseName) {
        double[] traveltime = new double[3];
        double d0 = raypath[0].computeStraightDistance(raypath[1]);
        traveltime = add(traveltime, calculateSegmentV(d0, raypath[0], raypath[1], phaseName));
        for (int i = 1; i < raypath.length - 1; i++) {
            d0 = raypath[i].computeStraightDistanceGeographical(raypath[i+1]);
            traveltime = add(traveltime, calculateSegmentV(d0, raypath[i], raypath[i+1], phaseName));
        }

        return traveltime;
    }

    /**
     * Compute travel times for a ray segment.
     * When maxSegmentLength is set and the segment is longer than it, the segment is divided into equal parts.
     * @param l (double) Length [km] of the segment.
     * @param loc1 ({@link FullPosition}) One end of the segment.
     * @param loc2 ({@link FullPosition}) The other end of the segment.
     * @param phaseName (String) Phase name.
     * @return (double[]) Travel times, in the same format as {@link #calculateOnePointV(double, FullPosition, FullPosition, String)}.
     * @since 2026/12/9
     * @author AI by otsuru
     */
    private double[] calculateSegmentV(double l, FullPosition loc1, FullPosition loc2, String phaseName) {
        if (maxSegmentLength <= 0. || l <= maxSegmentLength)
            return calculateOnePointV(l, loc1, loc2, phaseName);

        int n = (int) MathAid.ceil(l / maxSegmentLength);
        XYZ xyz1 = loc1.toXYZ();
        XYZ xyz2 = loc2.toXYZ();
        double[] times = new double[3];
        FullPosition start = loc1;
        for (int k = 1; k <= n; k++) {
            FullPosition end;
            if (k == n) {
                end = loc2;
            } else {
                double f = (double) k / n;
                end = new XYZ(xyz1.getX() + f * (xyz2.getX() - xyz1.getX()), xyz1.getY() + f * (xyz2.getY() - xyz1.getY()),
                        xyz1.getZ() + f * (xyz2.getZ() - xyz1.getZ())).toLocation();
            }
            times = add(times, calculateOnePointV(l / n, start, end, phaseName));
            start = end;
        }
        return times;
    }

    /**
     * Compute travel times for the part of the raypath above sea level beneath the observer.
     * The path is extended upward from the surface point of the raypath along the direction of its last segment.
     * The velocity there is assumed to be the same as that just below sea level beneath the observer.
     * This part does not exist in PREM, so the travel time in PREM is 0.
     * @param raypath ({@link FullPosition}[]) Raypath from the source to the observer.
     * @param phaseName (String) Phase name.
     * @param observerPosition ({@link HorizontalPosition}) Position of the observer.
     * @return (double[]) Travel times, in the same format as {@link #calculateOnePointV(double, FullPosition, FullPosition, String)}.
     * @since 2026/12/9
     * @author AI by otsuru
     */
    private double[] calculateElevationV(FullPosition[] raypath, String phaseName, HorizontalPosition observerPosition) {
        double[] times = new double[3];
        double elevation = elevationModel.getElevation(observerPosition);
        if (elevation <= 0. || raypath.length < 2)
            return times;

        // cosine of the incidence angle at the surface, estimated from the last segment of the raypath
        XYZ xyz1 = raypath[raypath.length - 2].toXYZ();
        XYZ xyz2 = raypath[raypath.length - 1].toXYZ();
        double dx = xyz2.getX() - xyz1.getX();
        double dy = xyz2.getY() - xyz1.getY();
        double dz = xyz2.getZ() - xyz1.getZ();
        double radius = Math.sqrt(xyz2.getX() * xyz2.getX() + xyz2.getY() * xyz2.getY() + xyz2.getZ() * xyz2.getZ());
        double cosIncidence = (dx * xyz2.getX() + dy * xyz2.getY() + dz * xyz2.getZ()) / (Math.sqrt(dx * dx + dy * dy + dz * dz) * radius);
        if (Math.abs(radius - TauPUtils.earth_radius) > 1e-3 || !(cosIncidence > 0.)) {
            System.err.println("!! Raypath does not end upward at the surface, skipping elevation: " + phaseName + " " + observerPosition);
            return times;
        }
        double l = elevation / cosIncidence;

        double r = TauPUtils.earth_radius - 1e-7;
        FullPosition loc = observerPosition.toFullPosition(r);
        double v, dlnV;
        if (arrivesAsSWave(phaseName)) {
            v = seismic3Dmodel.getVs(r);
            dlnV = seismic3Dmodel.getdlnVs(loc);
        } else {
            v = seismic3Dmodel.getVp(r);
            dlnV = seismic3Dmodel.getdlnVp(loc);
        }
        times[0] = computePerturbation(l, v, v, dlnV, dlnV);
        times[1] = l / v;
        times[2] = 0.;
        return times;
    }

    /**
     * Judge whether a phase arrives at the observer as an S wave, judging from the last letter of its name.
     * A trailing "m", which denotes a major arc phase, is ignored.
     * @param phaseName (String) Phase name.
     * @return (boolean) Whether the phase arrives as an S wave.
     * @since 2026/12/9
     * @author AI by otsuru
     */
    private static boolean arrivesAsSWave(String phaseName) {
        String name = phaseName.endsWith("m") ? phaseName.substring(0, phaseName.length() - 1) : phaseName;
        return name.endsWith("S");
    }

    /**
     * Compute the travel time perturbation for a ray segment.
     * By default, the first-order approximation -l * (dlnV1 + dlnV2) / (v1 + v2) is used.
     * When useExactPerturbation is true, 2l / (v1 (1+dlnV1) + v2 (1+dlnV2)) - 2l / (v1 + v2) is used.
     * @param l (double) Length [km] of the segment.
     * @param v1 (double) Reference velocity [km/s] at one end.
     * @param v2 (double) Reference velocity [km/s] at the other end.
     * @param dlnV1 (double) Perturbation at one end.
     * @param dlnV2 (double) Perturbation at the other end.
     * @return (double) Travel time perturbation [s].
     * @since 2026/12/9
     * @author AI by otsuru
     */
    private double computePerturbation(double l, double v1, double v2, double dlnV1, double dlnV2) {
        if (useExactPerturbation)
            return 2 * l / (v1 * (1 + dlnV1) + v2 * (1 + dlnV2)) - 2 * l / (v1 + v2);
        else
            return -l / (v1 + v2) * (dlnV1 + dlnV2);
    }


    private double[] calculateOnePointV(double l, FullPosition loc, String phaseName) {
        double[] times = new double[3];
        if (phaseName.equals("SKS") || phaseName.equals("SKKS") || phaseName.equals("SKKKS") || phaseName.equals("SKKKS") || phaseName.equals("S") || phaseName.equals("ScS")
                || phaseName.equals("ScSScS") || phaseName.equals("ScSScSScS")) {
            if (loc.getR() < 3480. && loc.getR() >= 1221.5) {
                times[0] = 0;
                times[1] = 0;
                times[2] = 0;
            }
            else {
                times[0] = -l / seismic3Dmodel.getVs(loc.getR()) * seismic3Dmodel.getdlnVs(loc);
                times[1] = l / seismic3Dmodel.getVs(loc.getR());
                times[2] = l / premStructure.getVshAt(loc.getR());
            }
        }
        else if (phaseName.equals("P") || phaseName.equals("PcP") || phaseName.equals("PKP") || phaseName.equals("PKKP") || phaseName.equals("PKKKP") || phaseName.equals("PKKKKP")
                || phaseName.equals("PKPm") || phaseName.equals("PKKPm") || phaseName.equals("PKKKPm") || phaseName.equals("PKKKKPm")) {
            times[0] = -l / seismic3Dmodel.getVp(loc.getR()) * seismic3Dmodel.getdlnVp(loc);
            times[1] = l / seismic3Dmodel.getVp(loc.getR());
            times[2] = l / premStructure.getVphAt(loc.getR());
        }
        else
            throw new RuntimeException("Phase not implemented yet " + phaseName);
        return times;
    }

    private double[] calculateOnePointV(double l, FullPosition loc1, FullPosition loc2, String phaseName) {
        double[] times = new double[3];
        if (phaseName.equals("SKS") || phaseName.equals("SKKS") || phaseName.equals("SKKKS") || phaseName.equals("SKKKS") || phaseName.equals("S") || phaseName.equals("ScS")
                || phaseName.equals("ScSScS") || phaseName.equals("ScSScSScS")
                || phaseName.equals("SKKSm") || phaseName.equals("SKSm")) {
            double r1, r2;
            if (loc1.getR() > loc2.getR()) {
                r1 = loc1.getR() - 1e-7;
                r2 = loc2.getR() + 1e-7;
            }
            else {
                r1 = loc1.getR() + 1e-7;
                r2 = loc2.getR() - 1e-7;
            }
            //fix
            if (loc1.getR() >= 3480 && r1 < 3480) r1 = 3480;
            if (loc2.getR() >= 3480 && r2 < 3480) r2 = 3480;
            //
            if (r1 < 3480. && r1 >= 1221.5) {
                times[0] = computePerturbation(l, seismic3Dmodel.getVp(r1), seismic3Dmodel.getVp(r2),
                        seismic3Dmodel.getdlnVp(loc1.toFullPosition(r1)), seismic3Dmodel.getdlnVp(loc2.toFullPosition(r2)));
                times[1] = 2 * l / (seismic3Dmodel.getVp(r1) + seismic3Dmodel.getVp(r2));
                times[2] = 2 * l / (premStructure.getVphAt(r1) + premStructure.getVphAt(r2));
            }
            else {
                times[0] = computePerturbation(l, seismic3Dmodel.getVs(r1), seismic3Dmodel.getVs(r2),
                        seismic3Dmodel.getdlnVs(loc1.toFullPosition(r1)), seismic3Dmodel.getdlnVs(loc2.toFullPosition(r2)));
                times[1] = 2 * l / (seismic3Dmodel.getVs(r1) + seismic3Dmodel.getVs(r2));
                times[2] = 2 * l / (premStructure.getVshAt(r1) + premStructure.getVshAt(r2));
            }
        }
        else if (phaseName.equals("PcS")) {
            double r1, r2;
            if (loc1.getR() > loc2.getR()) {
                r1 = loc1.getR() - 1e-7;
                r2 = loc2.getR() + 1e-7;
            }
            else {
                r1 = loc1.getR() + 1e-7;
                r2 = loc2.getR() - 1e-7;
            }
            //fix
            if (loc1.getR() >= 3480 && r1 < 3480) r1 = 3480;
            if (loc2.getR() >= 3480 && r2 < 3480) r2 = 3480;
            //
            if (r1 < r2) {
                times[0] = computePerturbation(l, seismic3Dmodel.getVp(r1), seismic3Dmodel.getVp(r2),
                        seismic3Dmodel.getdlnVp(loc1.toFullPosition(r1)), seismic3Dmodel.getdlnVp(loc2.toFullPosition(r2)));
                times[1] = 2 * l / (seismic3Dmodel.getVp(r1) + seismic3Dmodel.getVp(r2));
                times[2] = 2 * l / (premStructure.getVphAt(r1) + premStructure.getVphAt(r2));
            }
            else {
                times[0] = computePerturbation(l, seismic3Dmodel.getVs(r1), seismic3Dmodel.getVs(r2),
                        seismic3Dmodel.getdlnVs(loc1.toFullPosition(r1)), seismic3Dmodel.getdlnVs(loc2.toFullPosition(r2)));
                times[1] = 2 * l / (seismic3Dmodel.getVs(r1) + seismic3Dmodel.getVs(r2));
                times[2] = 2 * l / (premStructure.getVshAt(r1) + premStructure.getVshAt(r2));
            }
        }
        else if (phaseName.equals("P") || phaseName.equals("PcP") || phaseName.equals("PKP") || phaseName.equals("PKKP") || phaseName.equals("PKKKP") || phaseName.equals("PKKKKP")
                || phaseName.equals("PKPm") || phaseName.equals("PKKPm") || phaseName.equals("PKKKPm") || phaseName.equals("PKKKKPm")
                || phaseName.equals("PKiKP")) {
            double r1, r2;
            if (loc1.getR() > loc2.getR()) {
                r1 = loc1.getR() - 1e-5;
                r2 = loc2.getR() + 1e-5;
            }
            else {
                r1 = loc1.getR() + 1e-5;
                r2 = loc2.getR() - 1e-5;
            }
            times[0] = computePerturbation(l, seismic3Dmodel.getVp(r1), seismic3Dmodel.getVp(r2),
                        seismic3Dmodel.getdlnVp(loc1.toFullPosition(r1)), seismic3Dmodel.getdlnVp(loc2.toFullPosition(r2)));
            times[1] = 2 * l / (seismic3Dmodel.getVp(r1) + seismic3Dmodel.getVp(r2));
            times[2] = 2 * l / (premStructure.getVphAt(r1) + premStructure.getVphAt(r2));
        }
        else
            throw new RuntimeException("Phase not implemented yet " + phaseName);

        double fraction = computeFractionInRadiusRange(loc1.getR(), loc2.getR());
        if (fraction != 1.) {
            for (int i = 0; i < times.length; i++)
                times[i] *= fraction;
        }
        return times;
    }

    /**
     * Compute the fraction of a ray segment that lies within [lowerRadius:upperRadius].
     * The radius is assumed to change linearly along the segment.
     * @param radius1 (double) Radius [km] of one end of the segment.
     * @param radius2 (double) Radius [km] of the other end of the segment.
     * @return (double) Fraction of the segment within the range, in [0:1].
     * @since 2026/12/8
     * @author AI by otsuru
     */
    private double computeFractionInRadiusRange(double radius1, double radius2) {
        double low = Math.min(radius1, radius2);
        double high = Math.max(radius1, radius2);
        if (low >= lowerRadius && high <= upperRadius) return 1.;
        if (high <= lowerRadius || low >= upperRadius) return 0.;
        return (Math.min(high, upperRadius) - Math.max(low, lowerRadius)) / (high - low);
    }

    private double[] add(double[] d1, double[] d2) {
        double[] res = new double[d1.length];
        for (int i = 0; i < d1.length; i++)
            res[i] = d1[i] + d2[i];
        return res;
    }

    public Seismic3Dmodel getSeismic3Dmodel() {
        return seismic3Dmodel;
    }

    public void writeEventInformation(Path outpath) throws IOException {
        PrintWriter pw = new PrintWriter(outpath.toFile());
        raypathInformations.stream().map(r -> r.getEventData()).distinct().forEach(id -> pw.println(id + " " + id.getEventData().getCmtPosition()));
        pw.close();
    }

    public void writeStationInformation(Path outpath) throws IOException {
        PrintWriter pw = new PrintWriter(outpath.toFile());
        raypathInformations.stream().map(r -> r.getObserver()).distinct().forEach(station -> pw.println(station + " " + station.getPosition()));
        pw.close();
    }

    public void setIgnoreMantle(boolean value) {
        ignoreMantle = value;
    }

    public void setIgnoreCMBElevation(boolean value) {
        ignoreCMBElevation = value;
    }

    /**
     * Set the range of radius in which the effect of mantle velocity is integrated.
     * All of the perturbation, the travel time in the reference model of the 3D model, and the travel time in PREM
     * are integrated only within this range.
     * This does not affect the effect of CMB elevation.
     * By default, the whole raypath is used.
     * @param lowerRadius (double) Lower limit of radius [km].
     * @param upperRadius (double) Upper limit of radius [km].
     * @since 2026/12/8
     * @author AI by otsuru
     */
    public void setIntegrationRadiusRange(double lowerRadius, double upperRadius) {
        if (lowerRadius > upperRadius)
            throw new IllegalArgumentException("lowerRadius must not exceed upperRadius: " + lowerRadius + " " + upperRadius);
        this.lowerRadius = lowerRadius;
        this.upperRadius = upperRadius;
    }

    /**
     * Set whether to use transversely isotropic PREM instead of isotropic PREM to compute the travel time in PREM.
     * When true, Vsh and Vph of transversely isotropic PREM are used for S and P waves, respectively.
     * This does not affect the raypath, which is computed by TauP, nor the perturbation.
     * By default, isotropic PREM is used.
     * @param value (boolean) Whether to use transversely isotropic PREM.
     * @since 2026/12/8
     * @author AI by otsuru
     */
    public void setUseAnisotropicPREM(boolean value) {
        premStructure = value ? PolynomialStructure_old.PREM : PolynomialStructure_old.ISO_PREM;
    }

    /**
     * Set whether to compute the travel time perturbation exactly as the difference of slowness integrals,
     * instead of using the first-order approximation in the perturbation.
     * This is necessary when the perturbation is large, e.g. in the crust.
     * By default, the first-order approximation is used.
     * @param value (boolean) Whether to compute the perturbation exactly.
     * @since 2026/12/9
     * @author AI by otsuru
     */
    public void setUseExactPerturbation(boolean value) {
        useExactPerturbation = value;
    }

    /**
     * Set the maximum length of ray segments used in the integration of the effect of mantle velocity.
     * Segments of the raypath longer than this are divided into equal parts.
     * This is useful when the model has structures finer than the sampling of the raypath, e.g. crustal layers.
     * By default (or when a non-positive value is given), segments are not divided.
     * @param maxSegmentLength (double) Maximum length [km] of ray segments.
     * @since 2026/12/9
     * @author AI by otsuru
     */
    public void setMaxSegmentLength(double maxSegmentLength) {
        this.maxSegmentLength = maxSegmentLength;
    }

    /**
     * Set the model used to obtain the elevation of observers.
     * When set, the travel time through the part above sea level beneath each observer is added to
     * the travel time in the 3D model (not to that in PREM).
     * The velocity there is assumed to be the same as that of the 3D model just below sea level beneath the observer.
     * This is applied only when the upper limit of the integration range is at or above the surface of the Earth.
     * By default (or when null is given), elevation is not considered.
     * @param elevationModel ({@link CRUST1}) Model used to obtain the elevation of observers.
     * @since 2026/12/9
     * @author AI by otsuru
     */
    public void setElevationModel(CRUST1 elevationModel) {
        this.elevationModel = elevationModel;
    }
}
