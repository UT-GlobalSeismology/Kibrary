package io.github.afeborgeaud.tomotool.raytheory;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.apache.commons.cli.CommandLine;
import org.apache.commons.cli.Option;
import org.apache.commons.cli.Options;
import org.apache.commons.cli.ParseException;

import io.github.afeborgeaud.tomotool.topoModel.CRUST1;
import io.github.afeborgeaud.tomotool.topoModel.CrustCombinedModel;
import io.github.afeborgeaud.tomotool.topoModel.REVEAL;
import io.github.afeborgeaud.tomotool.topoModel.S20RTS;
import io.github.afeborgeaud.tomotool.topoModel.SEMUCBWM1;
import io.github.afeborgeaud.tomotool.topoModel.Seismic3Dmodel;
import io.github.kensuke1984.anisotime.Phase;
import io.github.kensuke1984.kibrary.Summon;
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
 * <p>
 * Optionally, the crustal model CRUST1.0 can be combined with the 3D model, and the elevation of observers can be considered.
 * Travel time perturbations are computed exactly (not with the first-order approximation),
 * with ray segments divided so that each is at most {@link #MAX_SEGMENT_LENGTH} long.
 *
 * @author ryoichi
 */

public class SingleRayCorrection{
    /**
     * Maximum length [km] of ray segments used in the integration.
     */
    private static final double MAX_SEGMENT_LENGTH = 1.;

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
     * the correction value contains effects that are not physically meaningful,
     * unless CRUST1.0 is combined or the 3D model has a reliable crust.
     * <ul>
     * <li> The crust of the reference model of the 3D model differs from that of PREM
     * (e.g. RefSEMUCB has a smooth crust with Moho at about 28 km depth, while PREM has Moho at 24.4 km depth),
     * so the difference of the reference travel times in the crust (roughly 0.5 s per crossing) is included.</li>
     * <li> The 3D model may not be defined in the crust (e.g. SEMUCBWM1 is defined only below 40 km depth,
     * and the value at 40 km depth is used above it), so the perturbation in the crust is not reliable.</li>
     * </ul>
     * To avoid these, combine CRUST1.0, or set rmax below the crust, e.g. 6331 (40 km depth) or 6346.6 (Moho of PREM).
     */
    private double rmax;
    /**
     * Path of the model file, needed for some 3D models. Null when not used.
     */
    private Path modelPath;
    /**
     * Directory of CRUST1.0 to be combined with the 3D model. Null when not used.
     */
    private Path crustPath;
    /**
     * Directory of CRUST1.0 to obtain the elevation of observers. Null when not used.
     */
    private Path elevationPath;
    /**
     * Model to obtain the elevation of observers. Null when elevation is not considered.
     */
    private CRUST1 elevationModel;
    /**
     * A tag to include in output file names, in addition to the name of the 3D model. Null when not used.
     */
    private String fileTag = null;
    /**
     * Whether to append the date string in output file names.
     */
    private boolean appendFileDate = true;

    /**
     * Compute mantle correction value at each raypath, using a single phase.
     * @param args (String[]) Options.
     * @throws IOException
     */
    public static void main(String[] args) throws IOException {
        Options options = defineOptions();
        try {
            run(Summon.parseArgs(options, args));
        } catch (ParseException e) {
            Summon.showUsage(options);
        }
    }

    /**
     * To be called from {@link Summon}.
     * @return (Options) Options that can be specified by user.
     * @since 2026/12/9
     * @author AI by otsuru
     */
    public static Options defineOptions() {
        Options options = Summon.defaultOptions();
        // input
        options.addOption(Option.builder("t").longOpt("timewindow").hasArg().argName("timewindowFile").required()
                .desc("Path of timewindow data file.").build());
        // model
        options.addOption(Option.builder("m").longOpt("model").hasArg().argName("model").required()
                .desc("3D model, from {semucb, s20rts, reveal}.").build());
        options.addOption(Option.builder("f").longOpt("modelFile").hasArg().argName("modelFile")
                .desc("Path of the model file. Required for reveal (the netCDF file of REVEAL).").build());
        options.addOption(Option.builder("C").longOpt("crust").hasArg().argName("crust1Folder")
                .desc("Directory of CRUST1.0 to be combined with the 3D model. CRUST1.0 is used above its Moho.").build());
        options.addOption(Option.builder("E").longOpt("elevation").hasArg().argName("crust1Folder")
                .desc("Directory of CRUST1.0 to consider the elevation of observers,"
                        + " using the average elevation of each cell. Effective only when upperRadius >= 6371.").build());
        // phase
        options.addOption(Option.builder("p").longOpt("phase").hasArg().argName("phase").required()
                .desc("Phase, from {S, P}.").build());
        // integration range
        options.addOption(Option.builder("r").longOpt("lowerRadius").hasArg().argName("radius")
                .desc("Lower limit of radius [km] of the range in which travel time is integrated. (6011)").build());
        options.addOption(Option.builder("R").longOpt("upperRadius").hasArg().argName("radius")
                .desc("Upper limit of radius [km] of the range in which travel time is integrated."
                        + " If the range includes the crust, the result is affected by the crust of the 3D model,"
                        + " which may be unreliable (e.g. semucb, s20rts); consider combining CRUST1.0 or using 6331 or 6346.6. (6371)").build());
        // output
        options.addOption(Option.builder("T").longOpt("tag").hasArg().argName("fileTag")
                .desc("A tag to include in output file name.").build());
        options.addOption(Option.builder("O").longOpt("omitDate")
                .desc("Omit date string in output file name.").build());
        return options;
    }

    /**
     * To be called from {@link Summon}.
     * @param cmdLine (CommandLine) Options specified by user.
     * @throws IOException
     * @since 2026/12/9
     * @author AI by otsuru
     */
    public static void run(CommandLine cmdLine) throws IOException {
        Path timewindowPath = Paths.get(cmdLine.getOptionValue("t"));
        String threedModel = cmdLine.getOptionValue("m");
        Path modelPath = cmdLine.hasOption("f") ? Paths.get(cmdLine.getOptionValue("f")) : null;
        Path crustPath = cmdLine.hasOption("C") ? Paths.get(cmdLine.getOptionValue("C")) : null;
        Path elevationPath = cmdLine.hasOption("E") ? Paths.get(cmdLine.getOptionValue("E")) : null;
        String phase = cmdLine.getOptionValue("p");
        double rmin = cmdLine.hasOption("r") ? Double.parseDouble(cmdLine.getOptionValue("r")) : 6011.;
        double rmax = cmdLine.hasOption("R") ? Double.parseDouble(cmdLine.getOptionValue("R")) : 6371.;
        String fileTag = cmdLine.hasOption("T") ? cmdLine.getOptionValue("T") : null;
        boolean appendFileDate = !cmdLine.hasOption("O");

        long startTime = System.nanoTime();
        System.err.println(SingleRayCorrection.class.getName() + " is going...");

        SingleRayCorrection src = new SingleRayCorrection(timewindowPath, threedModel, phase, rmin, rmax, modelPath, crustPath, elevationPath);
        src.setFileTag(fileTag);
        src.setAppendFileDate(appendFileDate);
        src.run();

        System.err.println(SingleRayCorrection.class.getName() + " finished in " + GadgetAid.toTimeString(System.nanoTime() - startTime));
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
        this(inputPath, threedModel, phase, rmin, rmax, null, null, null);
    }

    /**
     * @param inputPath (Path) Input timewindow file.
     * @param threedModel (String) Name of 3D model, from {semucb, s20rts, reveal}.
     * @param phase (String) Phase name.
     * @param rmin (double) Minimum radius [km] of the range in which travel time is integrated.
     * @param rmax (double) Maximum radius [km] of the range in which travel time is integrated.
     *          See the caution on the crust in the description of the field rmax.
     * @param modelPath (Path) Path of the model file. Required for reveal. Set null when not needed.
     * @param crustPath (Path) Directory of CRUST1.0 to be combined with the 3D model. Set null to not combine.
     * @param elevationPath (Path) Directory of CRUST1.0 to obtain the elevation of observers. Set null to not consider elevation.
     * @throws IOException
     * @since 2026/12/9
     * @author AI by otsuru
     */
    public SingleRayCorrection(Path inputPath, String threedModel, String phase, double rmin, double rmax,
            Path modelPath, Path crustPath, Path elevationPath) throws IOException {
        this.inputPath = inputPath;
        this.threeDmodel = threedModel;
        this.phaseName = phase;
        this.rmin = rmin;
        this.rmax = rmax;
        this.modelPath = modelPath;
        this.crustPath = crustPath;
        this.elevationPath = elevationPath;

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
        case "reveal" :
            if (modelPath == null)
                throw new IllegalArgumentException("Error: model file path must be set for 3D model " + threeDmodel);
            seismic3Dmodel = new REVEAL(modelPath);
            break;
        default:
            throw new RuntimeException("Error: 3D model " + threeDmodel + " not implemented yet");
        }

        // combine crustal model
        CRUST1 crustModel = null;
        if (crustPath != null) {
            crustModel = new CRUST1(crustPath);
            seismic3Dmodel = new CrustCombinedModel(seismic3Dmodel, crustModel);
        }
        // set model for elevation of observers
        if (elevationPath != null) {
            elevationModel = (crustModel != null && elevationPath.equals(crustPath)) ? crustModel : new CRUST1(elevationPath);
        }

        System.err.println("3D model: " + seismic3Dmodel.getName());
        System.err.println("Integration range: [" + rmin + ":" + rmax + "] km");
        System.err.println("Elevation of observers: " + (elevationModel != null ? "considered (CRUST1.0)" : "not considered"));
        if (elevationModel != null && rmax < 6371.)
            System.err.println("!! Elevation is not applied since rmax is below 6371.");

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
        String tag = (fileTag == null) ? threeDmodel : threeDmodel + "_" + fileTag;
        switch (phaseName) {
        case "S" :
            bouncepointPath = DatasetAid.generateOutputFilePath(Paths.get(""), "bouncepoint_S", tag, appendFileDate, dateString, ".lst");
            outPath = DatasetAid.generateOutputFilePath(Paths.get(""), "singleRayCorrection_S", tag, appendFileDate, dateString, ".dat");
            break;
        case "P" :
            bouncepointPath = DatasetAid.generateOutputFilePath(Paths.get(""), "bouncepoint_P", tag, appendFileDate, dateString, ".lst");
            outPath = DatasetAid.generateOutputFilePath(Paths.get(""), "singleRayCorrection_P", tag, appendFileDate, dateString, ".dat");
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
        traveltimetool.setUseExactPerturbation(true);
        traveltimetool.setMaxSegmentLength(MAX_SEGMENT_LENGTH);
        traveltimetool.setElevationModel(elevationModel);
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

    /**
     * Set a tag to include in output file names, in addition to the name of the 3D model.
     * @param fileTag (String) Tag. Set null to not use.
     * @since 2026/12/9
     * @author AI by otsuru
     */
    public void setFileTag(String fileTag) {
        this.fileTag = fileTag;
    }

    /**
     * Set whether to append the date string in output file names.
     * @param appendFileDate (boolean) Whether to append the date string. (true)
     * @since 2026/12/9
     * @author AI by otsuru
     */
    public void setAppendFileDate(boolean appendFileDate) {
        this.appendFileDate = appendFileDate;
    }
}
