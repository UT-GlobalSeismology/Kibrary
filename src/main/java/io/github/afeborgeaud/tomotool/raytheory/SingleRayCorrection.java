package io.github.afeborgeaud.tomotool.raytheory;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import io.github.afeborgeaud.tomotool.topoModel.S20RTS;
import io.github.afeborgeaud.tomotool.topoModel.SEMUCBWM1;
import io.github.afeborgeaud.tomotool.topoModel.Seismic3Dmodel;
import io.github.kensuke1984.anisotime.Phase;
import io.github.kensuke1984.kibrary.correction.StaticCorrectionData;
import io.github.kensuke1984.kibrary.correction.StaticCorrectionDataFile;
import io.github.kensuke1984.kibrary.timewindow.TimeWindowData;
import io.github.kensuke1984.kibrary.timewindow.TimeWindowDataFile;
import io.github.kensuke1984.kibrary.util.DatasetAid;
import io.github.kensuke1984.kibrary.util.GadgetAid;

/**
 * TODO CHECK ACURACY
 * Compute mantle correction value at each raypath.
 * Different from MantleCorrection, this class uses single phase to compute correction value.
 * Raypath informations are referred from {@link TimeWindowData}.
 *
 * The format of output file is same as {@link StaticCorrectionDataFile}.
 * bouncepoint.lst file includes following: obsever, event, bounce point position, and mantle correction value.
 *
 * @author ryoichi
 */

public class SingleRayCorrection{
    /**
     * Path to input timewindow file
     */
    private Path inputPath;
    /**
     * Seismic 3D model name
     */
    private String threeDmodel;
    /**
     * phase name (S or P)
     */
    private String phaseName;
    /**
     * Timewindow data
     */
    private Set<TimeWindowData> timewindows;
    /**
     * Seismic 3D model
     * Sould be selected from {@link SEMUCBWM1}, {@link S20RTS}
     */
    private Seismic3Dmodel seismic3Dmodel;
    /**
     * phase name ("S" or "P")
     */
    private String phaseNames;
    /**
     * Phase
     */
    private Phase[] phase;
    /**
     * Model nae to compute travel time
     */
    private String modelName;
    /**
     * Path to output file
     */
    private Path outPath;
    /**
     * Path to bouncepoint.lst
     */
    private Path bouncepointPath;
    /**
     * Mantle correction value;
     */
    private Set<StaticCorrectionData> corrections = new HashSet<>();
    /**
     * Information of bounce points
     */
    private Set<String> bounces = new HashSet<>();
    /**
     * Minimum radius [km] of the range in which travel time is integrated.
     */
    private double rmin;
    /**
     * Maximum radius [km] of the range in which travel time is integrated.
     * <p>
     * Caution on the crust: when the range includes the crust (e.g. rmax = 6371),
     * the correction value contains effects that are not physically meaningful.
     * <ul>
     * <li> The crust of the reference model of the 3D model differs from that of PREM
     * (e.g. RefSEMUCB has a smooth crust with Moho at about 28 km depth, while PREM has Moho at 24.4 km depth),
     * so the difference of the reference travel times in the crust (roughly 0.5 s per crossing) is included.</li>
     * <li> The 3D model may not be defined in the crust (e.g. SEMUCBWM1 is defined only below 40 km depth,
     * and the value at 40 km depth is used above it), so the perturbation in the crust is not reliable.</li>
     * </ul>
     * To avoid these, set rmax below the crust, e.g. 6331 (40 km depth) or 6346.6 (Moho of PREM).
     */
    private double rmax;

    public static void main(String[] args) throws IOException {

        if(args.length < 3 || 5 < args.length) {
            System.err.println("USAGE:");
            System.err.println("timewindow file path, 3Dmodel, phase, [rmin], [rmax]");
            System.err.println("Choose 3Dmodel from semucb, s20rts");
            System.err.println("Choose phase from S, P");
            System.err.println("rmin: minimum radius [km] of the range in which travel time is integrated (default: 6011)");
            System.err.println("rmax: maximum radius [km] of the range in which travel time is integrated (default: 6371)");
            System.err.println("  Caution: if the range includes the crust, the correction is affected by crustal differences");
            System.err.println("  between the reference model of the 3D model and PREM. Consider rmax = 6331 or 6346.6.");
        } else {
            long startTime = System.nanoTime();
            System.err.println(SingleRayCorrection.class.getName() + " is going...");

            double rmin = (args.length >= 4) ? Double.parseDouble(args[3].trim()) : 6011.;
            double rmax = (args.length >= 5) ? Double.parseDouble(args[4].trim()) : 6371.;
            SingleRayCorrection src = new SingleRayCorrection(Paths.get(args[0]), args[1].trim(), args[2].trim(), rmin, rmax);

            src.run();

            System.err.println(SingleRayCorrection.class.getName() + " finished in " + GadgetAid.toTimeString(System.nanoTime() - startTime));
        }
    }

    public SingleRayCorrection(Path inputPath, String threedModel, String phase) throws IOException {
        this(inputPath, threedModel, phase, 6011., 6371.);
    }

    /**
     * @param inputPath (Path) Input timewindow file.
     * @param threedModel (String) Name of 3D model.
     * @param phase (String) Phase name.
     * @param rmin (double) Minimum radius [km] of the range in which travel time is integrated.
     * @param rmax (double) Maximum radius [km] of the range in which travel time is integrated.
     *          See the caution on the crust in the description of the field rmax.
     * @throws IOException
     * @since 2026/12/8
     * @author AI by otsuru
     */
    public SingleRayCorrection(Path inputPath, String threedModel, String phase, double rmin, double rmax) throws IOException {
        this.inputPath = inputPath;
        this.threeDmodel = threedModel;
        this.phaseName = phase;
        this.rmin = rmin;
        this.rmax = rmax;

        set();
    }

    private void set() throws IOException {
        timewindows = TimeWindowDataFile.read(inputPath);

        // set 3D seismic model
        switch (threeDmodel) {
        case "semucb" :
            seismic3Dmodel = new SEMUCBWM1();
            break;
        case "s20rts" :
            seismic3Dmodel = new S20RTS();
            break;
        default:
            throw new RuntimeException("Error: 3D model " + threeDmodel + " not implemented yet");
        }

        switch (phaseName) {
        case "S" :
            phaseNames = "S";
            phase = new Phase[] {Phase.S};
            break;
        case "P" :
            phaseNames = "P";
            phase = new Phase[] {Phase.P};
            break;
        default :
            throw new RuntimeException("Error: phase " + phaseName + " not implemented yet");
        }

        modelName = "prem";
    }

    private void run() throws IOException {
        setOutput();

        if(timewindows == null || timewindows.isEmpty()) {
            throw new RuntimeException("Error: timewindow file is null or empty");
        } else {
            for(TimeWindowData window : timewindows) {
                Compute(window);
            }
        }

        writeResult();
    }

    /**
     * Set path to output file and bounce point file
     */
    private void setOutput() {
        String dateString = GadgetAid.getTemporaryString();
        switch (phaseName) {
        case "S" :
            bouncepointPath = DatasetAid.generateOutputFilePath(Paths.get(""), "bouncepoint_S", threeDmodel, true, dateString, ".lst");
            outPath = DatasetAid.generateOutputFilePath(Paths.get(""), "singleRayCorrection_S", threeDmodel, true, dateString, ".dat");
            break;
        case "P" :
            bouncepointPath = DatasetAid.generateOutputFilePath(Paths.get(""), "bouncepoint_P", threeDmodel, true, dateString, ".lst");
            outPath = DatasetAid.generateOutputFilePath(Paths.get(""), "singleRayCorrection_P", threeDmodel, true, dateString, ".dat");
            break;
        default :
            throw new RuntimeException("Error: phase " + phaseName + " not implemented yet");
        }
    }

    /**
     * Compute mantle correction value. Computation is excuted by using {@link Traveltime}.
     * @param window
     * @throws IOException
     */
    public void Compute(TimeWindowData window) throws IOException {
        List<RaypathInformation> raypathInformations = new ArrayList<>();
        raypathInformations.add(new RaypathInformation(window.getObserver(), window.getGlobalCMTID()));

        Traveltime traveltimetool = new Traveltime(raypathInformations, modelName, seismic3Dmodel, phaseNames);

        traveltimetool.setIgnoreMantle(false);
        traveltimetool.setIgnoreCMBElevation(true);
        traveltimetool.setIntegrationRadiusRange(rmin, rmax);
        traveltimetool.setUseAnisotropicPREM(true);
        traveltimetool.run();

        List<List<TraveltimeData>> ttData = traveltimetool.getMeasurements();

//        List<TraveltimeData> ttData_direct = new ArrayList<>();

        for (List<TraveltimeData> record : ttData) {
            Set<String> phases = record.stream().map(p -> p.getPhaseName()).collect(Collectors.toSet());
            if(phaseName.equals("P") && !(phases.contains("P"))) continue;
            if(phaseName.equals("S") && !(phases.contains("S"))) continue;
//            TraveltimeData ttdDir = null;
            TraveltimeData ttdDir = null;
            TraveltimeData ttd = null;
            for (int i = 0; i < record.size(); i++) {
                ttd = record.get(i);
                if (ttd.getPhaseName().equals(phaseName)) {
                    if (ttdDir == null) ttdDir = ttd;
                    else if (ttd.getAbsoluteTraveltimePREM() < ttdDir.getAbsoluteTraveltimePREM()) ttdDir = ttd;
//                      ttData_direct.add(ttd);
                }
            }
            // timeShift is defined as (synthetic - observed) arrival time, where synthetic is computed for PREM
            // and observed is assumed to follow the 3-D model.
            double shift = -ttdDir.getTraveltimePerturbationToPREM();

            StaticCorrectionData correction = new StaticCorrectionData(ttdDir.getObserver(), ttdDir.getGlobalCMTID()
                    , window.getComponent(), window.getStartTime(), shift, 1., phase);
            corrections.add(correction);
        }
    }

    /**
     * Write mantle correcction to output file.
     * @throws IOException
     */
    private void writeResult() throws IOException {
        StaticCorrectionDataFile.write(corrections, outPath);
    }
}