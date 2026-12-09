package io.github.kensuke1984.kibrary.visual.plot;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import io.github.kensuke1984.anisotime.Phase;
import io.github.kensuke1984.kibrary.Operation;
import io.github.kensuke1984.kibrary.Property;
import io.github.kensuke1984.kibrary.external.gnuplot.GnuplotColorName;
import io.github.kensuke1984.kibrary.external.gnuplot.GnuplotFile;
import io.github.kensuke1984.kibrary.math.CircularRange;
import io.github.kensuke1984.kibrary.math.LinearRange;
import io.github.kensuke1984.kibrary.selection.DataFeature;
import io.github.kensuke1984.kibrary.selection.DataFeatureListFile;
import io.github.kensuke1984.kibrary.timewindow.TravelTimeInformation;
import io.github.kensuke1984.kibrary.timewindow.TravelTimeInformationFile;
import io.github.kensuke1984.kibrary.util.DatasetAid;
import io.github.kensuke1984.kibrary.util.GadgetAid;
import io.github.kensuke1984.kibrary.util.MathAid;
import io.github.kensuke1984.kibrary.util.globalcmt.GlobalCMTID;
import io.github.kensuke1984.kibrary.util.sac.SACComponent;
import io.github.kensuke1984.kibrary.waveform.BasicID;
import io.github.kensuke1984.kibrary.waveform.BasicIDFile;
import io.github.kensuke1984.kibrary.waveform.BasicIDPairUp;

/**
 * Plots waveform data from a set of {@link BasicIDFile}.
 * For each event, a pdf file with waveforms for all observers will be created.
 * In each plot, the original observed waveform, the shifted observed waveform,
 * the synthetic waveform, and the residual waveform can be plotted.
 * Additional basic waveform folders can be given when plotting multiple synthetic seismograms.
 * <p>
 * Vertical lines of travel times can be displayed if a {@link TravelTimeInformationFile} is set as input.
 * Waveform statistics can be displayed if a {@link DataFeatureListFile} is set as input. {@link DataFeature}s with overlapping time windows are used.
 * <p>
 * The order of waveforms in each pdf file can be set by listing keys (such as observer, network, latitude, and distance) in order of priority.
 * <p>
 * Text files of waveform data will be created in event folders under their corresponding basic waveform folders.
 * Output pdf files and their corresponding plt files will be created in event directories under workPath.
 *
 * @since 2021/12/10
 * @version 2022/7/25 Renamed from WaveformPlotCreater to BasicWaveformPlotter.
 * @author otsuru
 */
public class BasicWaveformPlotter extends Operation {

    /**
     * Number of fields per page on output pdf file.
     */
    private static final int NUM_PER_PAGE = 12;
    /**
     * The time margin in the plot before the start time of the synthetic waveform.
     */
    private static final double FRONT_MARGIN = 10;

    private final Property property;
    /**
     * Path of the work folder.
     */
    private Path workPath;
    /**
     * A tag to include in output file names. When this is empty, no tag is used.
     */
    private String fileTag;
    /**
     * Components to use.
     */
    private Set<SACComponent> components;

    /**
     * Path of a basic waveform folder.
     */
    private Path mainBasicPath;
    /**
     * Path of reference waveform folder 1.
     */
    private Path refBasicPath1;
    /**
     * Path of reference waveform folder 2.
     */
    private Path refBasicPath2;
    /**
     * Path of a travel time information file.
     */
    private Path travelTimePath;
    /**
     * Path of a data feature list file.
     */
    private Path dataFeaturePath;

    /**
     * Events to work for. If this is empty, work for all events in workPath.
     */
    private Set<GlobalCMTID> tendEvents = new HashSet<>();
    /**
     * Whether to export individual files for each component.
     */
    private boolean splitComponents;
    /**
     * Comparator to decide the order of waveforms in each plot.
     */
    private Comparator<BasicID> sortComparator;
    /**
     * The time length to plot.
     */
    private double timeLength;
    /**
     * How much to scale up the residual waveform.
     */
    private double residualScale;

    private LinearRange distanceRange;
    private CircularRange azimuthRange;

    private int unshiftedObsStyle;
    private String unshiftedObsName;
    private int shiftedObsStyle;
    private String shiftedObsName;
    private int mainSynStyle;
    private String mainSynName;
    private int residualStyle;
    private String residualName;
    private int refSynStyle1;
    private String refSynName1;
    private int refSynStyle2;
    private String refSynName2;

    /**
     * Set of information of travel times.
     */
    private Set<TravelTimeInformation> travelTimeInfoSet;
    /**
     * Set of data features.
     */
    private Set<DataFeature> dataFeatureSet;

    /**
     * @param args (String[]) Arguments: none to create a property file, path of property file to run it.
     * @throws IOException
     */
    public static void main(String[] args) throws IOException {
        if (args.length == 0) writeDefaultPropertiesFile(null);
        else Operation.mainFromSubclass(args);
    }

    public static void writeDefaultPropertiesFile(String tag) throws IOException {
        String className = new Object(){}.getClass().getEnclosingClass().getSimpleName();
        Path outPath = DatasetAid.generateOutputFilePath(Paths.get(""), className, tag, true, null, ".properties");
        try (PrintWriter pw = new PrintWriter(Files.newBufferedWriter(outPath, StandardOpenOption.CREATE_NEW))) {
            pw.println("manhattan " + className);
            pw.println("##Path of work folder. (.)");
            pw.println("#workPath ");
            pw.println("##(String) A tag to include in output file names. If no tag is needed, leave this unset.");
            pw.println("#fileTag ");
            pw.println("##SacComponents to be used, listed using spaces. (Z R T)");
            pw.println("#components ");
            pw.println("##Path of a basic waveform folder. (.)");
            pw.println("#mainBasicPath ");
            pw.println("##Path of reference basic waveform folder 1, when plotting their waveforms.");
            pw.println("#refBasicPath1 ");
            pw.println("##Path of reference basic waveform folder 2, when plotting their waveforms.");
            pw.println("#refBasicPath2 ");
            pw.println("##Path of a travel time information file, if plotting travel times.");
            pw.println("#travelTimePath travelTime.inf");
            pw.println("##Path of a data feature list file, if displaying data statistics.");
            pw.println("#dataFeaturePath dataFeature.lst");
            pw.println("##GlobalCMTIDs of events to work for, listed using spaces. To use all events, leave this unset.");
            pw.println("#tendEvents ");
            pw.println("##(boolean) Whether to export individual files for each component. (true)");
            pw.println("#splitComponents ");
            pw.println("##Keys to sort waveforms by, listed using spaces in order of priority, from {obsrv, net, sta, lat, lon, dist, az, component}. (obsrv component)");
            pw.println("##  Add '-' before a key to sort in descending order (e.g. -lat). Remaining ties are broken by obsrv and component.");
            pw.println("#sortKeys ");
            pw.println("##(double) Time length of each plot [s]. (150)");
            pw.println("#timeLength ");
            pw.println("##(double) How much to scale up the residual waveform. (1)");
            pw.println("#residualScale ");
            pw.println("##(double) Lower limit of range of epicentral distance to be used [deg], inclusive; [0:upperDistance). (0)");
            pw.println("#lowerDistance ");
            pw.println("##(double) Upper limit of range of epicentral distance to be used [deg], exclusive; (lowerDistance:180]. (180)");
            pw.println("#upperDistance ");
            pw.println("##(double) Lower limit of range of azimuth to be used [deg], inclusive; [-180:360]. (0)");
            pw.println("#lowerAzimuth ");
            pw.println("##(double) Upper limit of range of azimuth to be used [deg], exclusive; [-180:360]. (360)");
            pw.println("#upperAzimuth ");
            pw.println("##Plot style for unshifted observed waveform, from {0:no plot, 1:gray, 2:black}. (1)");
            pw.println("#unshiftedObsStyle 0");
            pw.println("##Name for unshifted observed waveform. (unshifted)");
            pw.println("#unshiftedObsName ");
            pw.println("##Plot style for shifted observed waveform, from {0:no plot, 1:gray, 2:black}. (2)");
            pw.println("#shiftedObsStyle ");
            pw.println("##Name for shifted observed waveform. (shifted)");
            pw.println("#shiftedObsName observed");
            pw.println("##Plot style for main synthetic waveform, from {0:no plot, 1:red, 2:green, 3:blue}. (1)");
            pw.println("#mainSynStyle 2");
            pw.println("##Name for main synthetic waveform. (synthetic)");
            pw.println("#mainSynName recovered");
            pw.println("##Plot style for main residual waveform, from {0:no plot, 1:sky blue}. (1)");
            pw.println("#residualStyle 0");
            pw.println("##Name for main residual waveform. (residual)");
            pw.println("#residualName ");
            pw.println("##Plot style for reference synthetic waveform 1, from {0:no plot, 1:red, 2:green, 3:blue}. (0)");
            pw.println("#refSynStyle1 1");
            pw.println("##Name for reference synthetic waveform 1. (reference1)");
            pw.println("#refSynName1 initial");
            pw.println("##Plot style for reference synthetic waveform 2, from {0:no plot, 1:red, 2:green, 3:blue}. (0)");
            pw.println("#refSynStyle2 ");
            pw.println("##Name for reference synthetic waveform 2. (reference2)");
            pw.println("#refSynName2 ");
        }
        System.err.println(outPath + " is created.");
    }

    public BasicWaveformPlotter(Property property) throws IOException {
        this.property = (Property) property.clone();
    }

    @Override
    public void set() throws IOException {
        workPath = property.parsePath("workPath", ".", true, Paths.get(""));
        if (property.containsKey("fileTag")) fileTag = property.parseStringSingle("fileTag", null);
        components = Arrays.stream(property.parseStringArray("components", "Z R T"))
                .map(SACComponent::valueOf).collect(Collectors.toSet());

        mainBasicPath = property.parsePath("mainBasicPath", ".", true, workPath);
        if (property.containsKey("refBasicPath1"))
            refBasicPath1 = property.parsePath("refBasicPath1", ".", true, workPath);
        if (property.containsKey("refBasicPath2"))
            refBasicPath2 = property.parsePath("refBasicPath2", ".", true, workPath);
        if (property.containsKey("travelTimePath"))
            travelTimePath = property.parsePath("travelTimePath", null, true, workPath);
        if (property.containsKey("dataFeaturePath"))
            dataFeaturePath = property.parsePath("dataFeaturePath", null, true, workPath);

        if (property.containsKey("tendEvents")) {
            tendEvents = Arrays.stream(property.parseStringArray("tendEvents", null)).map(GlobalCMTID::new)
                    .collect(Collectors.toSet());
        }
        splitComponents = property.parseBoolean("splitComponents", "true");
        String[] sortKeys = property.parseStringArray("sortKeys", "obsrv component");
        Comparator<BasicID> comparator = comparatorFor(sortKeys[0]);
        for (int i = 1; i < sortKeys.length; i++) comparator = comparator.thenComparing(comparatorFor(sortKeys[i]));
        // break remaining ties so that the order is always determined
        sortComparator = comparator.thenComparing(BasicID::getObserver).thenComparing(BasicID::getSacComponent);
        timeLength = property.parseDouble("timeLength", "150");
        residualScale = property.parseDouble("residualScale", "1");

        double lowerDistance = property.parseDouble("lowerDistance", "0");
        double upperDistance = property.parseDouble("upperDistance", "180");
        distanceRange = new LinearRange("Distance", lowerDistance, upperDistance, 0.0, 180.0);

        double lowerAzimuth = property.parseDouble("lowerAzimuth", "0");
        double upperAzimuth = property.parseDouble("upperAzimuth", "360");
        azimuthRange = new CircularRange("Azimuth", lowerAzimuth, upperAzimuth, -180.0, 360.0);

        unshiftedObsStyle = property.parseInt("unshiftedObsStyle", "1");
        unshiftedObsName = property.parseString("unshiftedObsName", "unshifted");
        shiftedObsStyle = property.parseInt("shiftedObsStyle", "2");
        shiftedObsName = property.parseString("shiftedObsName", "shifted");
        mainSynStyle = property.parseInt("mainSynStyle", "1");
        mainSynName = property.parseString("mainSynName", "synthetic");
        residualStyle = property.parseInt("residualStyle", "1");
        residualName = property.parseString("residualName", "residual");
        refSynStyle1 = property.parseInt("refSynStyle1", "0");
        refSynName1 = property.parseString("refSynName1", "reference1");
        refSynStyle2 = property.parseInt("refSynStyle2", "0");
        refSynName2 = property.parseString("refSynName2", "reference2");
        if (refSynStyle1 != 0 && refBasicPath1 == null)
            throw new IllegalArgumentException("refBasicPath1 must be set when refSynStyle1 != 0");
        if (refSynStyle2 != 0 && refBasicPath2 == null)
            throw new IllegalArgumentException("refBasicPath2 must be set when refSynStyle2 != 0");
    }

    @Override
    public void run() throws IOException {
        String dateString = GadgetAid.getTemporaryString();

        // read main basic waveform folders and write waveforms to be used into txt files
        List<BasicID> mainBasicIDs = BasicIDFile.read(mainBasicPath, true).stream()
                .filter(id -> components.contains(id.getSacComponent())).collect(Collectors.toList());
        if (!tendEvents.isEmpty()) {
            mainBasicIDs = mainBasicIDs.stream().filter(id -> tendEvents.contains(id.getGlobalCMTID())).collect(Collectors.toList());
        }
        BasicIDFile.outputWaveformTxts(mainBasicIDs, mainBasicPath);

        // collect events included in mainBasicIDs
        Set<GlobalCMTID> events = mainBasicIDs.stream().map(id -> id.getGlobalCMTID()).distinct().collect(Collectors.toSet());
        if (!DatasetAid.checkNum(events.size(), "event", "events")) {
            return;
        }

        // read reference basic waveform folders and write waveforms to be used into txt files
        List<BasicID> refBasicIDs1 = null;
        if (refBasicPath1 != null) {
            refBasicIDs1 = BasicIDFile.read(refBasicPath1, true).stream()
                    .filter(id -> components.contains(id.getSacComponent()) && events.contains(id.getGlobalCMTID()))
                    .collect(Collectors.toList());
            BasicIDFile.outputWaveformTxts(refBasicIDs1, refBasicPath1);
        }
        List<BasicID> refBasicIDs2 = null;
        if (refBasicPath2 != null) {
            refBasicIDs2 = BasicIDFile.read(refBasicPath2, true).stream()
                    .filter(id -> components.contains(id.getSacComponent()) && events.contains(id.getGlobalCMTID()))
                    .collect(Collectors.toList());
            BasicIDFile.outputWaveformTxts(refBasicIDs2, refBasicPath2);
        }

        // read travel time information
        if (travelTimePath != null) {
            travelTimeInfoSet = TravelTimeInformationFile.read(travelTimePath);
        }

        // read data feature file
        if (dataFeaturePath != null) {
            dataFeatureSet = DataFeatureListFile.read(dataFeaturePath).stream()
                    .filter(feature -> components.contains(feature.getTimeWindow().getComponent()))
                    .collect(Collectors.toSet());
        }

        for (GlobalCMTID event : events) {

            // create plots under workPath
            Path eventPath = workPath.resolve(event.toString());
            Files.createDirectories(eventPath);
            if (splitComponents) {
                for (SACComponent component : components) {
                    List<BasicID> useIds = mainBasicIDs.stream()
                            .filter(id -> id.getSacComponent().equals(component) && id.getGlobalCMTID().equals(event))
                            .filter(id -> distanceRange.check(id.toDataEntry().computeEpicentralDistanceDeg()))
                            .filter(id -> azimuthRange.check(id.toDataEntry().computeAzimuthDeg()))
                            .sorted(sortComparator)
                            .collect(Collectors.toList());

                    // Here, generateOutputFilePath() is used in an irregular way, adding the component along with the file extension.
                    Path plotPath = DatasetAid.generateOutputFilePath(eventPath, "plot", fileTag, true, dateString, "_" + component.toString() + ".plt");
                    createPlot(eventPath, plotPath, useIds);
                }
            } else {
                List<BasicID> useIds = mainBasicIDs.stream()
                        .filter(id -> id.getGlobalCMTID().equals(event))
                        .filter(id -> distanceRange.check(id.toDataEntry().computeEpicentralDistanceDeg()))
                        .filter(id -> azimuthRange.check(id.toDataEntry().computeAzimuthDeg()))
                        .sorted(sortComparator)
                        .collect(Collectors.toList());

                Path plotPath = DatasetAid.generateOutputFilePath(eventPath, "plot", fileTag, true, dateString, ".plt");
                createPlot(eventPath, plotPath, useIds);
            }

        }
    }

    /**
     * Gets a comparator of {@link BasicID}s for a sort key.
     * @param sortKey (String) Sort key, from {obsrv, net, sta, lat, lon, dist, az, component}.
     *          When this starts with '-', the order is descending.
     * @return (Comparator) Comparator that sorts {@link BasicID}s in order of the specified key.
     *
     * @since 2026/12/9
     * @author AI by otsuru
     */
    private static Comparator<BasicID> comparatorFor(String sortKey) {
        boolean descending = sortKey.startsWith("-");
        String key = descending ? sortKey.substring(1) : sortKey;

        Comparator<BasicID> comparator;
        switch (key) {
        case "obsrv":
            comparator = Comparator.comparing(BasicID::getObserver);
            break;
        case "net":
            comparator = Comparator.comparing(id -> id.getObserver().getNetwork());
            break;
        case "sta":
            comparator = Comparator.comparing(id -> id.getObserver().getStation());
            break;
        case "lat":
            comparator = Comparator.comparingDouble(id -> id.getObserver().getPosition().getLatitude());
            break;
        case "lon":
            comparator = Comparator.comparingDouble(id -> id.getObserver().getPosition().getLongitude());
            break;
        case "dist":
            comparator = Comparator.comparingDouble(id -> id.toDataEntry().computeEpicentralDistanceDeg());
            break;
        case "az":
            comparator = Comparator.comparingDouble(id -> id.toDataEntry().computeAzimuthDeg());
            break;
        case "component":
            comparator = Comparator.comparing(BasicID::getSacComponent);
            break;
        default:
            throw new IllegalArgumentException("Invalid sortKey: " + sortKey);
        }
        return descending ? comparator.reversed() : comparator;
    }

    /**
     * @param eventPath (Path) Path of event folder.
     * @param plotPath (Path) Gnuplot file path.
     * @param ids (BasicID) IDs to be plotted
     * @throws IOException
     */
    private void createPlot(Path eventPath, Path plotPath, List<BasicID> ids) throws IOException {
        if (ids.size() == 0) {
            return;
        }

        BasicIDPairUp pairer = new BasicIDPairUp(ids, true);
        List<BasicID> obsList = pairer.getObsList();
        List<BasicID> synList = pairer.getSynList();

        GnuplotFile gnuplot = new GnuplotFile(plotPath);
        gnuplot.setOutput("pdf", plotPath.getFileName().toString().replace(".plt", ".pdf"), 21, 29.7, true);
        gnuplot.setMarginH(15, 5);
        gnuplot.setFont("Arial", 10, 8, 8, 8, 8);
        gnuplot.setCommonKey(true, false, "top right");

        int i;
        for (i = 0; i < obsList.size(); i++) {
            BasicID obsID = obsList.get(i);
            BasicID synID = synList.get(i);
            String txtFileName = BasicIDFile.getWaveformTxtFileName(obsID);

            // set xrange
            gnuplot.setXrange(synID.getStartTime() - FRONT_MARGIN, synID.getStartTime() - FRONT_MARGIN + timeLength);

            // display data of time window
            gnuplot.addLabel(obsID.getObserver().toPaddedInfoString() + " " + obsID.getSacComponent().toString(), "graph", 0.01, 0.95);
            gnuplot.addLabel(obsID.getGlobalCMTID().toString(), "graph", 0.01, 0.85);
            gnuplot.addLabel("dist: " + MathAid.roundToString(obsID.toDataEntry().computeEpicentralDistanceDeg(), 2)
                    + ", az: " + MathAid.roundToString(obsID.toDataEntry().computeAzimuthDeg(), 2), "graph", 0.01, 0.10);

            // plot waveforms
            // Absolute paths are used here because relative paths are hard to construct when workPath != mainBasicPath.
            String eventName = eventPath.getFileName().toString();
            gnuplot.addLine("0", BasicPlotAid.ZERO_APPEARANCE, "");
            Path mainFilePath = mainBasicPath.toAbsolutePath().resolve(eventName).resolve(txtFileName);
            if (unshiftedObsStyle != 0)
                gnuplot.addLine(mainFilePath.toString(), 1, 2, BasicPlotAid.switchObservedAppearance(unshiftedObsStyle), unshiftedObsName);
            if (shiftedObsStyle != 0)
                gnuplot.addLine(mainFilePath.toString(), 3, 2, BasicPlotAid.switchObservedAppearance(shiftedObsStyle), shiftedObsName);
            if (mainSynStyle != 0)
                gnuplot.addLine(mainFilePath.toString(), 3, 4, BasicPlotAid.switchSyntheticAppearance(mainSynStyle), mainSynName);
            if (residualStyle != 0)
                gnuplot.addLine(mainFilePath.toString(), "3:(($2-$4)*" + residualScale + ")",
                        BasicPlotAid.switchResidualAppearance(residualStyle), residualName + " * " + residualScale);
            if (refSynStyle1 != 0) {
                Path refFilePath1 = refBasicPath1.toAbsolutePath().resolve(eventName).resolve(txtFileName);
                gnuplot.addLine(refFilePath1.toString(), 3, 4, BasicPlotAid.switchSyntheticAppearance(refSynStyle1), refSynName1);
            }
            if (refSynStyle2 != 0) {
                Path refFilePath2 = refBasicPath2.toAbsolutePath().resolve(eventName).resolve(txtFileName);
                gnuplot.addLine(refFilePath2.toString(), 3, 4, BasicPlotAid.switchSyntheticAppearance(refSynStyle2), refSynName2);
            }

            // add vertical lines and labels of travel times
            if (travelTimeInfoSet != null) {
                travelTimeInfoSet.stream()
                        .filter(info -> info.getEvent().equals(obsID.getGlobalCMTID()) && info.getObserver().equals(obsID.getObserver()))
                        .forEach(info -> {
                            Map<Phase, Double> usePhaseMap = info.getUsePhases();
                            for (Map.Entry<Phase, Double> entry : usePhaseMap.entrySet()) {
                                gnuplot.addArrow(entry.getValue(), BasicPlotAid.USE_PHASE_APPEARANCE);
                                gnuplot.addLabel(entry.getKey().toString(), "first", entry.getValue(), "graph", 0.95, GnuplotColorName.turquoise);
                            }
                            Map<Phase, Double> avoidPhaseMap = info.getAvoidPhases();
                            for (Map.Entry<Phase, Double> entry : avoidPhaseMap.entrySet()) {
                                gnuplot.addArrow(entry.getValue(), BasicPlotAid.AVOID_PHASE_APPEARANCE);
                                gnuplot.addLabel(entry.getKey().toString(), "first", entry.getValue(), "graph", 0.95, GnuplotColorName.violet);
                            }
                        });
            }

            // add data feature statistics
            if (dataFeatureSet != null) {
                List<DataFeature> features = dataFeatureSet.stream()
                        .filter(feature -> feature.getTimeWindow().toDataEntry().equals(synID.toDataEntry())
                                && feature.getTimeWindow().overlaps(synID.toTimeWindow()))
                        .collect(Collectors.toList());
                if (features.size() != 1) throw new IllegalStateException("0 or more than 1 data features for " + synID);
                DataFeature feature = features.get(0);

                gnuplot.addLabel("Variance: " + feature.getVariance(), "graph", 0.78, 0.90);
                gnuplot.addLabel("Correlation: " + feature.getCorrelation(), "graph", 0.78, 0.80);
                gnuplot.addLabel("Amp. ratio: " + feature.getAbsRatio(), "graph", 0.78, 0.70);
                gnuplot.addLabel("S/N: " + feature.getSNRatio(), "graph", 0.78, 0.40);
                gnuplot.addLabel("obsS/N: " + feature.getObsSNRatio(), "graph", 0.78, 0.30);
                gnuplot.addLabel("synS/N: " + feature.getSynSNRatio(), "graph", 0.78, 0.20);
                gnuplot.addLabel(feature.isSelected() ? "O" : "X", "graph", 0.78, 0.10);
            }

            // this is not done for the last obsID because we don't want an extra blank page to be created
            if ((i + 1) < obsList.size()) {
                if ((i + 1) % NUM_PER_PAGE == 0) {
                    gnuplot.nextPage();
                } else {
                    gnuplot.nextField();
                }
            }
        }
        // fill the last page with blank fields so that fields on the last page will get the same size as those on other pages
        while (i % NUM_PER_PAGE != 0) {
            i++;
            gnuplot.nextField();
        }

        gnuplot.write();
        if (!gnuplot.execute()) System.err.println("gnuplot failed!!");
    }

}
