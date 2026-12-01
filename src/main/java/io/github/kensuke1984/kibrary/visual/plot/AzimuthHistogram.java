package io.github.kensuke1984.kibrary.visual.plot;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.apache.commons.cli.CommandLine;
import org.apache.commons.cli.Option;
import org.apache.commons.cli.OptionGroup;
import org.apache.commons.cli.Options;
import org.apache.commons.cli.ParseException;
import org.apache.commons.math3.util.Precision;
import edu.sc.seis.TauP.TauModelException;
import io.github.kensuke1984.kibrary.Summon;
import io.github.kensuke1984.kibrary.external.TauPPierceWrapper;
import io.github.kensuke1984.kibrary.external.gnuplot.GnuplotFile;
import io.github.kensuke1984.kibrary.inversion.EntryWeightListFile;
import io.github.kensuke1984.kibrary.util.DatasetAid;
import io.github.kensuke1984.kibrary.util.FileAid;
import io.github.kensuke1984.kibrary.util.MathAid;
import io.github.kensuke1984.kibrary.util.data.DataEntry;
import io.github.kensuke1984.kibrary.util.data.DataEntryListFile;
import io.github.kensuke1984.kibrary.util.earth.FullPosition;
import io.github.kensuke1984.kibrary.util.earth.HorizontalPosition;
import io.github.kensuke1984.kibrary.util.sac.SACComponent;

/**
 * Creates histogram of records in a dataset by azimuth. Source azimuth, back azimuth, or turning point azimuth can be used.
 * A {@link DataEntryListFile} is used as input.
 * <p>
 * Weights for each bin can be decided in "weighting" mode. The weights will be exported in {@link EntryWeightListFile}.
 * <p>
 * By default, the number of records in the range [180:360) are overlapped on range [0:180).
 * (ex. A record with azimuth 240 is counted as having azimuth 60.)
 * This can be suppressed by setting the "expand" option.
 *
 * @since 2017/10/12
 * @author Anselme
 *
 * @version 2022/8/12 Renamed and moved from util.statistics.HistogramAzimuth to visual.AzimuthHistogram.
 * @author otsuru
 */
public class AzimuthHistogram {

    /**
     * Creates histogram of azimuth based on a {@link DataEntryListFile}.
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
     */
    public static Options defineOptions() {
        Options options = Summon.defaultOptions();

        // input
        OptionGroup inputOption = new OptionGroup();
        inputOption.setRequired(true);
        inputOption.addOption(Option.builder("e").longOpt("dataEntryFile").hasArg().argName("dataEntryFile")
                .desc("Path of data entry list file.").build());
        inputOption.addOption(Option.builder("w").longOpt("weightFile").hasArg().argName("weightListFile")
                .desc("Path of data entry weight list file.").build());
        options.addOptionGroup(inputOption);
        options.addOption(Option.builder("f").longOpt("originalEntryFile").hasArg().argName("dataEntryFile")
                .desc("Path of data entry list file for data before selection.").build());

        // settings
        options.addOption(Option.builder("c").longOpt("components").hasArg().argName("components")
                .desc("Components to use, listed using commas. (Z,R,T)").build());
        // histogram visual
        options.addOption(Option.builder("i").longOpt("interval").hasArg().argName("interval")
                .desc("Interval of azimuth in histogram. (5)").build());
        options.addOption(Option.builder("x").longOpt("xtics").hasArg().argName("xtics")
                .desc("Interval of x tics. (30)").build());
        options.addOption(Option.builder("m").longOpt("minAzimuth").hasArg().argName("minAzimuth")
                .desc("Minimum azimuth in histogram. (0)").build());
        options.addOption(Option.builder("M").longOpt("maxAzimuth").hasArg().argName("maxAzimuth")
                .desc("Maximum azimuth in histogram. (180)").build());
        options.addOption(Option.builder("E").longOpt("expand")
                .desc("Expand azimuth range to [0:360), not overlapping onto [0:180) range.").build());
        // type of azimuth to use
        OptionGroup azimuthOption = new OptionGroup();
        azimuthOption.addOption(Option.builder("b").longOpt("back")
                .desc("Use back azimuth.").build());
        azimuthOption.addOption(Option.builder("t").longOpt("turning")
                .desc("Use turning point azimuth.").build());
        options.addOptionGroup(azimuthOption);
        // TauP settings
        options.addOption(Option.builder("s").longOpt("structure").hasArg().argName("structure")
                .desc("Name of structure to use to compute turning point. (prem)").build());
        options.addOption(Option.builder("p").longOpt("phase").hasArg().argName("phase")
                .desc("Name of phase to use to compute turning point. (ScS)").build());
        // weighting
        options.addOption(Option.builder("W").longOpt("weight")
                .desc("Decide weights.").build());

        // output
        options.addOption(Option.builder("T").longOpt("tag").hasArg().argName("folderTag")
                .desc("A tag to include in output folder name.").build());
        options.addOption(Option.builder("O").longOpt("omitDate")
                .desc("Omit date string in output folder name.").build());

        return options;
    }

    /**
     * To be called from {@link Summon}.
     * @param cmdLine (CommandLine) Options specified by user.
     * @throws IOException
     */
    public static void run(CommandLine cmdLine) throws IOException {
        String folderTag = cmdLine.hasOption("T") ? cmdLine.getOptionValue("T") : null;
        boolean appendFolderDate = !cmdLine.hasOption("O");
        Set<SACComponent> components = cmdLine.hasOption("c")
                ? Arrays.stream(cmdLine.getOptionValue("c").split(",")).map(SACComponent::valueOf).collect(Collectors.toSet())
                : SACComponent.componentSetOf("ZRT");

        // read input file
        Set<DataEntry> entrySet;
        Map<DataEntry, Double> weightMap = null;
        if (cmdLine.hasOption("e")) {
            Path dataEntryPath = Paths.get(cmdLine.getOptionValue("e"));
            entrySet = DataEntryListFile.readAsSet(dataEntryPath).stream()
                    .filter(entry -> components.contains(entry.getComponent())).collect(Collectors.toSet());
        } else if (cmdLine.hasOption("w")) {
            Path entryWeightPath = Paths.get(cmdLine.getOptionValue("w"));
            weightMap = EntryWeightListFile.read(entryWeightPath);
            entrySet = weightMap.keySet().stream()
                    .filter(entry -> components.contains(entry.getComponent())).collect(Collectors.toSet());
        } else {
            throw new IllegalArgumentException("Data entry list file or data entry weight list file must be set.");
        }
        // read data entry list file for data before selection, if given
        Set<DataEntry> originalEntrySet = null;
        if (cmdLine.hasOption("f")) {
            Path originalEntryPath = Paths.get(cmdLine.getOptionValue("f"));
            originalEntrySet = DataEntryListFile.readAsSet(originalEntryPath).stream()
                    .filter(entry -> components.contains(entry.getComponent())).collect(Collectors.toSet());

            // warn if some entries are not included in data before selection, since then the histogram does not show rejected data correctly
            Set<DataEntry> notIncludedEntrySet = new HashSet<>(entrySet);
            notIncludedEntrySet.removeAll(originalEntrySet);
            if (!notIncludedEntrySet.isEmpty()) {
                System.err.println("!! " + MathAid.switchSingularPlural(notIncludedEntrySet.size(), "data entry is", "data entries are")
                        + " not included in " + originalEntryPath + "; histogram may not show rejected data correctly.");
            }
        }

        double interval = cmdLine.hasOption("i") ? Double.parseDouble(cmdLine.getOptionValue("i")) : 5;
        double xtics = cmdLine.hasOption("x") ? Double.parseDouble(cmdLine.getOptionValue("x")) : 30;
        double minimum = cmdLine.hasOption("m") ? Double.parseDouble(cmdLine.getOptionValue("m")) : 0;
        double maximum = cmdLine.hasOption("M") ? Double.parseDouble(cmdLine.getOptionValue("M")) : 180;
        boolean expand = cmdLine.hasOption("E");
        boolean useBackAzimuth = cmdLine.hasOption("b");
        boolean useTurningAzimuth = cmdLine.hasOption("t");
        String structureName = cmdLine.hasOption("s") ? cmdLine.getOptionValue("s") : "prem";
        String turningPointPhase = cmdLine.hasOption("p") ? cmdLine.getOptionValue("p") : "ScS";
        boolean conductWeighting = cmdLine.hasOption("W");

        // if using turning point azimuth, compute using TauPPierce
        TauPPierceWrapper pierceTool = null;
        if (useTurningAzimuth) {
            try {
                pierceTool = new TauPPierceWrapper(structureName, turningPointPhase);
                // compute also for data before selection, if given
                Set<DataEntry> pierceEntrySet = new HashSet<>(entrySet);
                if (originalEntrySet != null) pierceEntrySet.addAll(originalEntrySet);
                pierceTool.compute(pierceEntrySet);
            } catch (TauModelException e) {
                throw new RuntimeException(e);
            }
        }

        // count number of records in each interval
        int domainWidth = expand ? 360 : 180;
        int[] numberOfRecords = new int[(int) MathAid.ceil(domainWidth / interval)];
        double[] weightedNumberOfRecords = new double[numberOfRecords.length];
        Map<DataEntry, Double> azimuthMap = new HashMap<>();
        for (DataEntry entry : entrySet) {
            if (useTurningAzimuth && !pierceTool.hasRaypaths(entry)) {
                System.err.println("Cannot compute turning point for " + entry + ", skipping.");
                continue;
            }
            double azimuth = computeAzimuthDeg(entry, useBackAzimuth, useTurningAzimuth, pierceTool);

            if (!expand && azimuth > 180) azimuth -= 180;
            numberOfRecords[(int) (azimuth / interval)]++;
            azimuthMap.put(entry, azimuth);

            // if weight file is input, count up weighted number of records
            if (weightMap != null) weightedNumberOfRecords[(int) (azimuth / interval)] += weightMap.get(entry);
        }

        // count number of records in each interval for data before selection
        int[] numberOfOriginalRecords = null;
        if (originalEntrySet != null) {
            numberOfOriginalRecords = new int[numberOfRecords.length];
            for (DataEntry entry : originalEntrySet) {
                if (useTurningAzimuth && !pierceTool.hasRaypaths(entry)) {
                    System.err.println("Cannot compute turning point for " + entry + ", skipping.");
                    continue;
                }
                double azimuth = computeAzimuthDeg(entry, useBackAzimuth, useTurningAzimuth, pierceTool);

                if (!expand && azimuth > 180) azimuth -= 180;
                numberOfOriginalRecords[(int) (azimuth / interval)]++;
            }
        }

        // decide weights
        if (weightMap == null) {
            double[] weights = decideWeights(numberOfRecords, conductWeighting);

            // record weight for each entry
            weightMap = new HashMap<>();
            if (conductWeighting) {
                for (DataEntry entry : entrySet) {
                    if (!azimuthMap.containsKey(entry)) {
                        // If raypath with no azimuth information exists, weights cannot be computed.
                        throw new IllegalStateException("No information for " + entry + ".");
                    }
                    double weight = weights[(int) (azimuthMap.get(entry) / interval)];
                    weightMap.put(entry, weight);
                }
            }

            // calculate weighted number of records
            for (int i = 0; i < numberOfRecords.length; i++) {
                weightedNumberOfRecords[i] = numberOfRecords[i] * weights[i];
            }
        }

        // output
        String typeName;
        String xlabel;
        if (useTurningAzimuth) {
            typeName = "turnAz";
            xlabel = "Turning point azimuth";
        } else if (useBackAzimuth) {
            typeName = "backAz";
            xlabel = "Back azimuth";
        } else {
            typeName = "sourceAz";
            xlabel = "Source azimuth";
        }
        Path outPath = DatasetAid.createOutputFolder(Paths.get(""), typeName + "Histogram", folderTag, appendFolderDate, null);
        Path txtPath = outPath.resolve(typeName + "Histogram.txt");
        Path scriptPath = outPath.resolve(typeName + "Histogram.plt");
        Path weightPath = outPath.resolve("entryWeight_" + typeName + ".lst");
        // weighted histogram is plotted when weights are decided or when weight file is input
        boolean plotWeighted = conductWeighting || cmdLine.hasOption("w");
        writeHistogramData(txtPath, interval, domainWidth, minimum, maximum, numberOfRecords, weightedNumberOfRecords, numberOfOriginalRecords);
        createScript(scriptPath, xlabel, interval, minimum, maximum, xtics, plotWeighted, numberOfOriginalRecords != null);
        if (conductWeighting) EntryWeightListFile.write(weightMap, weightPath);
    }

    /**
     * Computes azimuth of a data entry.
     * @param entry ({@link DataEntry}) Data entry to compute azimuth for.
     * @param useBackAzimuth (boolean) Whether to use back azimuth.
     * @param useTurningAzimuth (boolean) Whether to use turning point azimuth.
     * @param pierceTool ({@link TauPPierceWrapper}) Tool that has raypaths of the data entry. Used only when using turning point azimuth.
     * @return (double) Azimuth [deg].
     *
     * @since 2026/11/30
     * @author AI by otsuru
     */
    private static double computeAzimuthDeg(DataEntry entry, boolean useBackAzimuth, boolean useTurningAzimuth,
            TauPPierceWrapper pierceTool) {
        FullPosition eventPosition = entry.getEvent().getEventData().getCmtPosition();
        HorizontalPosition observerPosition = entry.getObserver().getPosition();

        if (useTurningAzimuth) {
            // When there are several raypaths for a given phase name, the first arrival is chosen.
            // When there are multiple bottoming points for a raypath, the first one is used.
            // Any phase (except for "p" or "s") should have a bottoming point, so a non-existence is not considered.
            return pierceTool.get(entry, 0).computeTurningAzimuthDeg(0);
        } else if (useBackAzimuth) {
            return eventPosition.computeBackAzimuthDeg(observerPosition);
        } else {
            return eventPosition.computeAzimuthDeg(observerPosition);
        }
    }

    private static void writeHistogramData(Path txtPath, double interval, double domainWidth, double minimum, double maximum, int[] numberOfRecords, double[] weightedNumberOfRecords,
            int[] numberOfOriginalRecords) throws IOException {
        // figure out which domain the minimum and maximum are in
        int minLoop = (int) MathAid.floor(minimum / domainWidth);
        int maxLoop = (int) MathAid.ceil(maximum / domainWidth) - 1;
        try (PrintWriter pw = new PrintWriter(Files.newBufferedWriter(txtPath))) {
            // output for all domains needed in the plot
            for (int loop = minLoop; loop <= maxLoop; loop++) {
                for (int i = 0; i < numberOfRecords.length; i++) {
                    String line = String.format("%.2f %d %.1f", i * interval + loop * domainWidth, numberOfRecords[i], weightedNumberOfRecords[i]);
                    // append number of records before selection as 4th column, if given
                    if (numberOfOriginalRecords != null) line += String.format(" %d", numberOfOriginalRecords[i]);
                    pw.println(line);
                }
            }
        }
    }

    private static void createScript(Path scriptPath, String xlabel, double interval, double minimum, double maximum, double xtics,
            boolean plotWeighted, boolean plotOriginal) throws IOException {
        String fileNameRoot = FileAid.extractNameRoot(scriptPath);

        try (PrintWriter pw = new PrintWriter(Files.newBufferedWriter(scriptPath))) {
            pw.println("set term pngcairo enhanced font 'Helvetica,20'");
            pw.println("#set key samplen 2");
            pw.println("#set key top left reverse Left");
            pw.println("set xlabel '" + xlabel + " ({/Symbol \\260})'");
            pw.println("set ylabel 'Number of records'");
            pw.println("set xrange [" + minimum + ":" + maximum + "]");
            pw.println("set xtics " + xtics + " nomirror");
            pw.println("set ytics nomirror");
            pw.println("set style fill solid border lc rgb 'black'");
            pw.println("set sample 11");
            pw.println("set output '" + fileNameRoot + ".png'");
            // show key only when 2 or more histograms are plotted
            boolean showKey = plotOriginal || plotWeighted;
            pw.print("plot ");
            // histogram of data before selection is plotted first so that it is placed behind
            if (plotOriginal) {
                pw.println("'" + fileNameRoot + ".txt' u ($1+" + (interval / 2) + "):4 w boxes lw 2 lc rgb '#ffeb80' title 'rejected', \\");
                pw.print("     ");
            }
            pw.print("'" + fileNameRoot + ".txt' u ($1+" + (interval / 2) + "):2 w boxes lw 2 lc 'gold' "
                    + (showKey ? "title 'selected'" : "notitle"));
            if (plotWeighted) {
                pw.println(", \\");
                pw.println("     '" + fileNameRoot + ".txt' u ($1+" + (interval / 2) + "):3 w boxes fs transparent pattern 4 "
                        + "lw 1.0 lc 'web-blue' title 'weighted'");
            } else {
                pw.println();
            }
        }

        GnuplotFile histogramPlot = new GnuplotFile(scriptPath);
        histogramPlot.execute();

//        profilePlot.setOutput("png", fileNameRoot + ".png", 640, 480, false);
//        profilePlot.setFont("Arial", 20, 15, 15, 15, 10);
//        profilePlot.unsetKey();
//        profilePlot.setXlabel("Azimuth (deg)");
//        profilePlot.setYlabel("Number of records");
//        profilePlot.setXrange(minimum, maximum);
    }

    private static double[] decideWeights(int[] numberOfRecords, boolean weigh) {
        double[] weights = new double[numberOfRecords.length];
        if (weigh) {
            // average number of records in each bin (only bins with at least 1 record are considered)
            double average = Arrays.stream(numberOfRecords).filter(n -> n > 0).asDoubleStream().average().getAsDouble();
            // weight for each bin
            for (int i = 0; i < weights.length; i++) {
                if (numberOfRecords[i] > 0) {
                    double x = numberOfRecords[i] / average;
                    double weight = (1.0 - Math.exp(-3.0 * x)) / (1.0 - Math.exp(-3.0)) / x;
                    weights[i] = Precision.round(weight, 3);
                } else {
                    weights[i] = 0.0;
                }
            }
        } else {
            // when not weighting, set all weights to 1
            for (int i = 0; i < weights.length; i++) {
                weights[i] = 1.0;
            }
        }
        return weights;
    }

}
