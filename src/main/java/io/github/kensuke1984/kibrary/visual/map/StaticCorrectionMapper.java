package io.github.kensuke1984.kibrary.visual.map;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;
import io.github.kensuke1984.kibrary.Operation;
import io.github.kensuke1984.kibrary.Property;
import io.github.kensuke1984.kibrary.correction.StaticCorrectionData;
import io.github.kensuke1984.kibrary.correction.StaticCorrectionDataFile;
import io.github.kensuke1984.kibrary.util.DatasetAid;
import io.github.kensuke1984.kibrary.util.MathAid;
import io.github.kensuke1984.kibrary.util.data.DataEntry;
import io.github.kensuke1984.kibrary.util.data.DataEntryListFile;
import io.github.kensuke1984.kibrary.util.data.Observer;
import io.github.kensuke1984.kibrary.util.earth.HorizontalPosition;
import io.github.kensuke1984.kibrary.util.globalcmt.GlobalCMTID;
import io.github.kensuke1984.kibrary.util.sac.SACComponent;

/**
 * Operation to map time shifts of static corrections at events and at observers.
 * <p>
 * Static corrections are read from a {@link StaticCorrectionDataFile}.
 * When a {@link DataEntryListFile} is given, only static corrections whose data entries are included in it are used.
 * <p>
 * Maps for events and for observers are created for each of the selected averaging modes, which are:
 * <ul>
 * <li> 0: the mean time shift for each event (or observer), plotted at its position.</li>
 * <li> 1: the average of the mean time shifts of events (or observers) located in each longitude-latitude grid cell.</li>
 * <li> 2: the average of the time shifts of all records whose events (or observers) are located in each longitude-latitude grid cell.</li>
 * </ul>
 * <p>
 * This class creates a shellscript that uses GMT to draw the maps.
 *
 * @since 2026/12/4
 * @author AI by otsuru
 */
public class StaticCorrectionMapper extends Operation {

    // averaging modes, corresponding to the numbers written in the property file
    private static final int MEAN_FOR_EACH = 0;
    private static final int GRID_OF_MEANS = 1;
    private static final int GRID_OF_RECORDS = 2;
    /**
     * Number of decimal places to output time shift values with.
     */
    private static final int DECIMALS = 3;
    /**
     * RGB level of gray to use at the center of color palette for grid maps.
     */
    private static final int GRAY_LEVEL = 200;
    /**
     * Fraction of the color palette range (from the center) in which colors are blended toward gray for grid maps.
     */
    private static final double GRAY_RANGE_FRACTION = 0.5;

    private final Property property;
    /**
     * Path of the work folder.
     */
    private Path workPath;
    /**
     * A tag to include in output folder name. When this is empty, no tag is used.
     */
    private String folderTag;
    /**
     * Whether to append date string at end of output folder name.
     */
    private boolean appendFolderDate;
    /**
     * Components to use.
     */
    private Set<SACComponent> components;

    /**
     * Path of the input static correction file.
     */
    private Path staticCorrectionPath;
    /**
     * Path of a data entry list file to select static corrections with.
     */
    private Path dataEntryPath;

    /**
     * Modes of averaging time shifts.
     */
    private Set<Integer> averagingModes;
    /**
     * Interval of longitude-latitude grid [deg].
     */
    private double gridInterval;
    /**
     * Map region in the form lonMin/lonMax/latMin/latMax, when it is set manually.
     */
    private String mapRegion;
    /**
     * Code for GMT map projection following '-J'. (ex.: Q20).
     */
    private String mapProjectionCode;
    private boolean forSlides;
    /**
     * Range of time shift color scale [s].
     */
    private double scale;
    private int cpStyle;

    /**
     * Path of the output folder.
     */
    private Path outPath;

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
            pw.println("##(String) A tag to include in output folder name. If no tag is needed, leave this unset.");
            pw.println("#folderTag ");
            pw.println("##(boolean) Whether to append date string at end of output folder name. (true)");
            pw.println("#appendFolderDate false");
            pw.println("##SacComponents of data to be used, listed using spaces. (Z R T)");
            pw.println("#components ");
            pw.println("##Path of a static correction file, must be set.");
            pw.println("#staticCorrectionPath staticCorrection.dat");
            pw.println("##Path of a data entry list file, when selecting static corrections to use.");
            pw.println("#dataEntryPath dataEntry.lst");
            pw.println("##(int[]) Modes of averaging time shifts, listed using spaces, from {0: mean for each event and observer,");
            pw.println("##  1: grid average of means for each event and observer, 2: grid average of all records}. (0)");
            pw.println("#averagingModes ");
            pw.println("##(double) Interval of longitude-latitude grid [deg], used when averagingModes includes 1 or 2; (0:180], must divide 180. (1)");
            pw.println("#gridInterval ");
            pw.println("##To specify the map region, set it in the form lonMin/lonMax/latMin/latMax.");
            pw.println("#mapRegion -180/180/-90/90");
            pw.println("##Code for GMT map projection following '-J'. (Q20)");
            pw.println("#mapProjectionCode ");
            pw.println("##(boolean) Whether to enlarge labels in the figure to use for slides. (true)");
            pw.println("#forSlides ");
            pw.println("##(double) Range of time shift color scale [s]; (0:). (10)");
            pw.println("#scale ");
            pw.println("##Style of color palette, from {0: red-turquoise, 1: orange-skyblue, 2: red-purple}. (1)");
            pw.println("#cpStyle ");
        }
        System.err.println(outPath + " is created.");
    }

    public StaticCorrectionMapper(Property property) throws IOException {
        this.property = (Property) property.clone();
    }

    @Override
    public void set() throws IOException {
        workPath = property.parsePath("workPath", ".", true, Paths.get(""));
        if (property.containsKey("folderTag")) folderTag = property.parseStringSingle("folderTag", null);
        appendFolderDate = property.parseBoolean("appendFolderDate", "true");
        components = Arrays.stream(property.parseStringArray("components", "Z R T"))
                .map(SACComponent::valueOf).collect(Collectors.toSet());

        staticCorrectionPath = property.parsePath("staticCorrectionPath", null, true, workPath);
        if (property.containsKey("dataEntryPath")) {
            dataEntryPath = property.parsePath("dataEntryPath", null, true, workPath);
        }

        averagingModes = Arrays.stream(property.parseIntArray("averagingModes", "0")).boxed()
                .collect(Collectors.toCollection(TreeSet::new));
        for (int mode : averagingModes) {
            if (mode != MEAN_FOR_EACH && mode != GRID_OF_MEANS && mode != GRID_OF_RECORDS)
                throw new IllegalArgumentException("averagingModes " + mode + " is invalid; must be from {0, 1, 2}");
        }
        gridInterval = property.parseDouble("gridInterval", "1");
        if (averagingModes.contains(GRID_OF_MEANS) || averagingModes.contains(GRID_OF_RECORDS)) {
            if (gridInterval <= 0 || 180 < gridInterval || !MathAid.isInteger(180 / gridInterval))
                throw new IllegalArgumentException("gridInterval " + gridInterval + " is invalid; must be in (0:180] and divide 180");
        }

        if (property.containsKey("mapRegion")) mapRegion = property.parseString("mapRegion", null);
        mapProjectionCode = property.parseString("mapProjectionCode", "Q20");
        forSlides = property.parseBoolean("forSlides", "true");
        scale = property.parseDouble("scale", "10");
        if (scale <= 0) throw new IllegalArgumentException("scale " + scale + " is invalid; must be positive");
        cpStyle = property.parseInt("cpStyle", "1");
        if (cpStyle < 0 || 2 < cpStyle) throw new IllegalArgumentException("cpStyle " + cpStyle + " is invalid; must be from {0, 1, 2}");
    }

    @Override
    public void run() throws IOException {

        // read static corrections
        Set<StaticCorrectionData> readCorrections = StaticCorrectionDataFile.read(staticCorrectionPath);
        // select static corrections
        Set<DataEntry> entrySet = (dataEntryPath != null) ? DataEntryListFile.readAsSet(dataEntryPath) : null;
        List<StaticCorrectionData> corrections = readCorrections.stream()
                .filter(correction -> components.contains(correction.getComponent()))
                .filter(correction -> entrySet == null || entrySet.contains(
                        new DataEntry(correction.getGlobalCMTID(), correction.getObserver(), correction.getComponent())))
                .collect(Collectors.toList());
        if (!DatasetAid.checkNum(corrections.size(), "static correction", "static corrections")) return;

        // collect positions of events and observers
        Map<GlobalCMTID, HorizontalPosition> eventPositionMap = corrections.stream()
                .map(StaticCorrectionData::getGlobalCMTID).distinct()
                .collect(Collectors.toMap(Function.identity(), event -> event.getEventData().getCmtPosition().toHorizontalPosition()));
        Map<Observer, HorizontalPosition> observerPositionMap = corrections.stream()
                .map(StaticCorrectionData::getObserver).distinct()
                .collect(Collectors.toMap(Function.identity(), Observer::getPosition));

        // decide map region
        if (mapRegion == null) {
            Set<HorizontalPosition> positions = new HashSet<>(eventPositionMap.values());
            positions.addAll(observerPositionMap.values());
            mapRegion = ScalarMapShellscript.decideMapRegion(positions);
        }

        // create output folder
        outPath = DatasetAid.createOutputFolder(workPath, "staticCorrectionMap", folderTag, appendFolderDate, null);
        property.write(outPath.resolve("_" + this.getClass().getSimpleName() + ".properties"));

        // output time shift files
        outputTimeshiftFiles(corrections, StaticCorrectionData::getGlobalCMTID, eventPositionMap, "event");
        outputTimeshiftFiles(corrections, StaticCorrectionData::getObserver, observerPositionMap, "observer");

        // output shellscript
        ScalarMapShellscript.writeCpMaster(outPath.resolve("cp_master.cpt"), cpStyle, forSlides);
        if (averagingModes.contains(GRID_OF_MEANS) || averagingModes.contains(GRID_OF_RECORDS)) {
            writeGridCpMaster(outPath.resolve("cp_master.cpt"), outPath.resolve("cp_masterGrid.cpt"));
        }
        Path scriptPath = outPath.resolve("staticCorrectionMap.sh");
        writeShellscript(scriptPath);
        System.err.println("After this finishes, please enter " + outPath + "/ and run " + scriptPath.getFileName());
    }

    /**
     * Writes files of time shifts averaged by events or observers, for each averaging mode.
     * @param <K> Type of key to average time shifts by.
     * @param corrections (List of {@link StaticCorrectionData}) Static corrections to use.
     * @param keyFunction (Function) Function to obtain the key from a static correction.
     * @param positionMap (Map of K to {@link HorizontalPosition}) Positions of each key.
     * @param typeName (String) Name of key type, to be used in file names.
     * @throws IOException
     */
    private <K extends Comparable<K>> void outputTimeshiftFiles(List<StaticCorrectionData> corrections,
            Function<StaticCorrectionData, K> keyFunction, Map<K, HorizontalPosition> positionMap, String typeName) throws IOException {
        Map<K, Double> meanMap = corrections.stream()
                .collect(Collectors.groupingBy(keyFunction, Collectors.averagingDouble(StaticCorrectionData::getTimeshift)));
        Map<K, Long> countMap = corrections.stream()
                .collect(Collectors.groupingBy(keyFunction, Collectors.counting()));
        List<K> sortedKeys = meanMap.keySet().stream().sorted().collect(Collectors.toList());

        for (int mode : averagingModes) {
            List<String> lines;
            switch (mode) {
            case MEAN_FOR_EACH:
                // key lat lon meanTimeshift nRecords
                lines = sortedKeys.stream().map(key -> key + " " + positionMap.get(key) + " "
                        + MathAid.roundToString(meanMap.get(key), DECIMALS) + " " + countMap.get(key))
                        .collect(Collectors.toList());
                break;
            case GRID_OF_MEANS:
                lines = averageInGrid(sortedKeys.stream().map(positionMap::get).collect(Collectors.toList()),
                        sortedKeys.stream().map(meanMap::get).collect(Collectors.toList()));
                break;
            case GRID_OF_RECORDS:
                lines = averageInGrid(corrections.stream().map(correction -> positionMap.get(keyFunction.apply(correction)))
                        .collect(Collectors.toList()),
                        corrections.stream().map(StaticCorrectionData::getTimeshift).collect(Collectors.toList()));
                break;
            default:
                throw new IllegalArgumentException("Unknown averaging mode " + mode);
            }
            Files.write(outPath.resolve(nameRootFor(typeName, mode) + ".txt"), lines);
        }
    }

    /**
     * Averages values in each longitude-latitude grid cell.
     * Output line: latCenter lonCenter meanValue nSamples
     * Only cells with samples are included.
     * @param positions (List of {@link HorizontalPosition}) Positions of samples.
     * @param values (List of Double) Values of samples, in the same order as positions.
     * @return (List of String) Output lines for grid cells with samples.
     */
    private List<String> averageInGrid(List<HorizontalPosition> positions, List<Double> values) {
        int nLatitude = (int) Math.round(180 / gridInterval);
        int nLongitude = (int) Math.round(360 / gridInterval);
        double[][] sums = new double[nLatitude][nLongitude];
        int[][] counts = new int[nLatitude][nLongitude];

        for (int k = 0; k < positions.size(); k++) {
            HorizontalPosition position = positions.get(k);
            // latitude 90 is included in the top cell; longitude is in [-180:180)
            int iLatitude = Math.min((int) MathAid.floor((position.getLatitude() + 90) / gridInterval), nLatitude - 1);
            int iLongitude = Math.min((int) MathAid.floor((position.getLongitude() + 180) / gridInterval), nLongitude - 1);
            sums[iLatitude][iLongitude] += values.get(k);
            counts[iLatitude][iLongitude]++;
        }

        List<String> lines = new ArrayList<>();
        for (int i = 0; i < nLatitude; i++) {
            for (int j = 0; j < nLongitude; j++) {
                if (counts[i][j] == 0) continue;
                HorizontalPosition center = new HorizontalPosition(-90 + (i + 0.5) * gridInterval, -180 + (j + 0.5) * gridInterval);
                lines.add(center + " " + MathAid.roundToString(sums[i][j] / counts[i][j], DECIMALS) + " " + counts[i][j]);
            }
        }
        return lines;
    }

    private void writeShellscript(Path scriptPath) throws IOException {
        String fontSize = forSlides ? "25p" : "15p";
        String scaleWidth = forSlides ? "12" : "10";
        String tickString = ScalarMapShellscript.decideTickSpacing(mapRegion);
        String[] typeNames = {"event", "observer"};

        try (PrintWriter pw = new PrintWriter(Files.newBufferedWriter(scriptPath))) {
            pw.println("#!/bin/sh");
            pw.println("");
            pw.println("#------- GMT options");
            pw.println("gmt set COLOR_MODEL RGB");
            pw.println("gmt set PS_MEDIA 1500x1500");
            pw.println("gmt set PS_PAGE_ORIENTATION landscape");
            pw.println("gmt set MAP_DEFAULT_PEN black");
            pw.println("gmt set MAP_TITLE_OFFSET 1p");
            pw.println("gmt set FONT " + fontSize);
            pw.println("");
            pw.println("#------- Map parameters");
            pw.println("R='-R" + mapRegion + "'");
            pw.println("J='-J" + mapProjectionCode + "'");
            pw.println("B='-B" + tickString + "'");
            pw.println("");
            pw.println("#------- Color palette");
            pw.println("MP=" + scale);
            pw.println("gmt makecpt -Ccp_master.cpt -T-$MP/$MP > cp.cpt");
            if (averagingModes.contains(GRID_OF_MEANS) || averagingModes.contains(GRID_OF_RECORDS)) {
                pw.println("gmt makecpt -Ccp_masterGrid.cpt -T-$MP/$MP > cp_grid.cpt");
            }
            pw.println("");

            // grids
            if (averagingModes.contains(GRID_OF_MEANS) || averagingModes.contains(GRID_OF_RECORDS)) {
                pw.println("#------- Grids");
                for (int mode : averagingModes) {
                    if (mode == MEAN_FOR_EACH) continue;
                    for (String typeName : typeNames) {
                        String nameRoot = nameRootFor(typeName, mode);
                        pw.println("awk '{print $2, $1, $3}' " + nameRoot + ".txt | gmt xyz2grd -G" + nameRoot + ".grd"
                                + " -R-180/180/-90/90 -I" + MathAid.simplestString(gridInterval) + " -r -fg");
                    }
                }
                pw.println("");
            }

            // maps
            for (int mode : averagingModes) {
                for (String typeName : typeNames) {
                    String nameRoot = nameRootFor(typeName, mode);
                    pw.println("#------- " + nameRoot + "Map");
                    pw.println("gmt begin " + nameRoot + "Map eps,pdf,png");
                    // grid maps use color palette that is gray near the center
                    String cpFileName = (mode == MEAN_FOR_EACH) ? "cp.cpt" : "cp_grid.cpt";
                    if (mode == MEAN_FOR_EACH) {
                        String symbol = typeName.equals("event") ? "-Sa0.4" : "-Si0.3";
                        pw.println("gmt pscoast -Ggray90 -Wthinnest,gray50 $B -BWeSn+t\"" + titleFor(typeName, mode) + "\" $J $R");
                        pw.println("awk '{print $2, $3, $4}' " + nameRoot + ".txt | gmt psxy -: " + symbol + " -Ccp.cpt -Wthinnest");
                    } else {
                        pw.println("gmt grdimage " + nameRoot + ".grd -C" + cpFileName + " $B -BWeSn+t\"" + titleFor(typeName, mode) + "\" $J $R");
                        pw.println("gmt pscoast -Wthinnest,black -A500");
                    }
                    pw.println("gmt psscale -C" + cpFileName + " -DJCB+w" + scaleWidth + "/0.6+o0/2c+h+e -B$MP+l\"Time shift (s)\"");
                    pw.println("gmt end");
                    pw.println("");
                }
            }

            pw.println("#-------- Clear");
            pw.println("rm -rf cp.cpt cp_grid.cpt gmt.conf gmt.history");
            pw.println("echo \"Done!\"");
        }
        scriptPath.toFile().setExecutable(true);
    }

    /**
     * Creates a master color palette for grid maps from an existing master color palette,
     * where colors near the center are blended toward gray so that they can be distinguished from the white background.
     * The blending weight is 1 at the center and decreases linearly to 0
     * at {@value #GRAY_RANGE_FRACTION} of the maximum absolute value in the color palette.
     * Each color slice is blended based on the value at its midpoint, so that slices with a uniform color remain uniform.
     * @param masterPath (Path) Input master color palette file.
     * @param outputPath (Path) Output color palette file.
     * @throws IOException
     */
    private static void writeGridCpMaster(Path masterPath, Path outputPath) throws IOException {
        List<String> masterLines = Files.readAllLines(masterPath);

        // find maximum absolute value in color palette
        double maxAbsValue = 0;
        for (String line : masterLines) {
            String[] parts = line.trim().split("\\s+");
            if (parts.length != 8) continue;
            maxAbsValue = Math.max(maxAbsValue, Math.abs(Double.parseDouble(parts[0])));
            maxAbsValue = Math.max(maxAbsValue, Math.abs(Double.parseDouble(parts[4])));
        }
        double grayRange = maxAbsValue * GRAY_RANGE_FRACTION;

        List<String> lines = new ArrayList<>();
        for (String line : masterLines) {
            String[] parts = line.trim().split("\\s+");
            // keep B, F, and N lines as they are
            if (parts.length != 8) {
                lines.add(line);
                continue;
            }
            double midValue = (Double.parseDouble(parts[0]) + Double.parseDouble(parts[4])) / 2;
            double weight = Math.max(0, 1 - Math.abs(midValue) / grayRange);
            lines.add(parts[0] + " " + blendToGray(parts, 1, weight) + "  " + parts[4] + " " + blendToGray(parts, 5, weight));
        }
        Files.write(outputPath, lines);
    }

    /**
     * Blends an RGB color toward gray.
     * @param parts (String[]) Parts of a color palette line.
     * @param start (int) Index of the R value in parts.
     * @param weight (double) Weight of gray; [0:1].
     * @return (String) Blended color in the form "R G B".
     */
    private static String blendToGray(String[] parts, int start, double weight) {
        String[] rgb = new String[3];
        for (int i = 0; i < 3; i++) {
            double value = (1 - weight) * Double.parseDouble(parts[start + i]) + weight * GRAY_LEVEL;
            rgb[i] = String.valueOf(Math.round(value));
        }
        return String.join(" ", rgb);
    }

    private static String nameRootFor(String typeName, int mode) {
        switch (mode) {
        case MEAN_FOR_EACH:
            return typeName + "Timeshift";
        case GRID_OF_MEANS:
            return typeName + "TimeshiftMeanGrid";
        case GRID_OF_RECORDS:
            return typeName + "TimeshiftRecordGrid";
        default:
            throw new IllegalArgumentException("Unknown averaging mode " + mode);
        }
    }

    private static String titleFor(String typeName, int mode) {
        // use "station" instead of "observer" in titles
        String displayName = typeName.equals("observer") ? "station" : typeName;
        switch (mode) {
        case MEAN_FOR_EACH:
            return "Mean time shift for each " + displayName;
        case GRID_OF_MEANS:
            return "Grid average of means for each " + displayName;
        case GRID_OF_RECORDS:
            return "Grid average of records at " + displayName + "s";
        default:
            throw new IllegalArgumentException("Unknown averaging mode " + mode);
        }
    }

}
