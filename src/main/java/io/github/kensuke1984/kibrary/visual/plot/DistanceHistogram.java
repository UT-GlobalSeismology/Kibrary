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
import io.github.kensuke1984.kibrary.Summon;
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
 * Creates histogram of records in a dataset by epicentral distance.
 * A {@link DataEntryListFile} is used as input.
 * <p>
 * Weights for each bin can be decided in "weighting" mode. The weights will be exported in {@link EntryWeightListFile}.
 *
 * @since 2017/4/13
 * @author Anselme
 *
 * @version 2022/8/12 Renamed and moved from util.statistics.Histogram to visual.DistanceHistogram.
 * @author otsuru
 */
public class DistanceHistogram {

    /**
     * Creates histogram of epicentral distance based on a {@link DataEntryListFile}.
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
                .desc("Interval of distance in histogram. (2)").build());
        options.addOption(Option.builder("x").longOpt("xtics").hasArg().argName("xtics")
                .desc("Interval of x tics. (10)").build());
        options.addOption(Option.builder("m").longOpt("minDistance").hasArg().argName("minDistance")
                .desc("Minimum distance in histogram. (0)").build());
        options.addOption(Option.builder("M").longOpt("maxDistance").hasArg().argName("maxDistance")
                .desc("Maximum distance in histogram. (180)").build());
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

        double interval = cmdLine.hasOption("i") ? Double.parseDouble(cmdLine.getOptionValue("i")) : 2;
        double xtics = cmdLine.hasOption("x") ? Double.parseDouble(cmdLine.getOptionValue("x")) : 10;
        double minimum = cmdLine.hasOption("m") ? Double.parseDouble(cmdLine.getOptionValue("m")) : 0;
        double maximum = cmdLine.hasOption("M") ? Double.parseDouble(cmdLine.getOptionValue("M")) : 180;
        boolean conductWeighting = cmdLine.hasOption("W");

        // count number of records in each interval
        int[] numberOfRecords = new int[(int) MathAid.ceil(360 / interval)];
        double[] weightedNumberOfRecords = new double[numberOfRecords.length];
        Map<DataEntry, Double> distanceMap = new HashMap<>();
        for (DataEntry entry : entrySet) {
            FullPosition eventPosition = entry.getEvent().getEventData().getCmtPosition();
            HorizontalPosition observerPosition = entry.getObserver().getPosition();
            double epicentralDistance = eventPosition.computeEpicentralDistanceDeg(observerPosition);
            numberOfRecords[(int) (epicentralDistance / interval)]++;
            distanceMap.put(entry, epicentralDistance);

            // if weight file is input, count up weighted number of records
            if (weightMap != null) weightedNumberOfRecords[(int) (epicentralDistance / interval)] += weightMap.get(entry);
        }

        // count number of records in each interval for data before selection
        int[] numberOfOriginalRecords = null;
        if (originalEntrySet != null) {
            numberOfOriginalRecords = new int[numberOfRecords.length];
            for (DataEntry entry : originalEntrySet) {
                FullPosition eventPosition = entry.getEvent().getEventData().getCmtPosition();
                HorizontalPosition observerPosition = entry.getObserver().getPosition();
                double epicentralDistance = eventPosition.computeEpicentralDistanceDeg(observerPosition);
                numberOfOriginalRecords[(int) (epicentralDistance / interval)]++;
            }
        }

        // decide weights
        if (weightMap == null) {
            double[] weights = decideWeights(numberOfRecords, conductWeighting);

            // record weight for each entry
            weightMap = new HashMap<>();
            if (conductWeighting) {
                for (DataEntry entry : entrySet) {
                    double weight = weights[(int) (distanceMap.get(entry) / interval)];
                    weightMap.put(entry, weight);
                }
            }

            // calculate weighted number of records
            for (int i = 0; i < numberOfRecords.length; i++) {
                weightedNumberOfRecords[i] = numberOfRecords[i] * weights[i];
            }
        }

        // output
        Path outPath = DatasetAid.createOutputFolder(Paths.get(""), "distHistogram", folderTag, appendFolderDate, null);
        Path txtPath = outPath.resolve("distHistogram.txt");
        Path scriptPath = outPath.resolve("distHistogram.plt");
        Path weightPath = outPath.resolve("entryWeight_dist.lst");
        // weighted histogram is plotted when weights are decided or when weight file is input
        boolean plotWeighted = conductWeighting || cmdLine.hasOption("w");
        writeHistogramData(txtPath, interval, numberOfRecords, weightedNumberOfRecords, numberOfOriginalRecords);
        createScript(scriptPath, interval, minimum, maximum, xtics, plotWeighted, numberOfOriginalRecords != null);
        if (conductWeighting) EntryWeightListFile.write(weightMap, weightPath);
    }

    private static void writeHistogramData(Path txtPath, double interval, int[] numberOfRecords, double[] weightedNumberOfRecords,
            int[] numberOfOriginalRecords) throws IOException {
        try (PrintWriter pw = new PrintWriter(Files.newBufferedWriter(txtPath))) {
            for (int i = 0; i < numberOfRecords.length; i++) {
                String line = String.format("%.2f %d %.1f", i * interval, numberOfRecords[i], weightedNumberOfRecords[i]);
                // append number of records before selection as 4th column, if given
                if (numberOfOriginalRecords != null) line += String.format(" %d", numberOfOriginalRecords[i]);
                pw.println(line);
            }
        }
    }

    private static void createScript(Path scriptPath, double interval, double minimum, double maximum, double xtics,
            boolean plotWeighted, boolean plotOriginal) throws IOException {
        String fileNameRoot = FileAid.extractNameRoot(scriptPath);

        try (PrintWriter pw = new PrintWriter(Files.newBufferedWriter(scriptPath))) {
            pw.println("set term pngcairo enhanced font 'Helvetica,20'");
            pw.println("#set key samplen 2");
            pw.println("#set key top left reverse Left");
            pw.println("set xlabel 'Epicentral distance ({/Symbol \\260})'");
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
                pw.println("'" + fileNameRoot + ".txt' u ($1+" + (interval / 2) + "):4 w boxes lw 2.5 lc rgb '#eed0ee' title 'rejected', \\");
                pw.print("     ");
            }
            pw.print("'" + fileNameRoot + ".txt' u ($1+" + (interval / 2) + "):2 w boxes lw 2.5 lc 'plum' "
                    + (showKey ? "title 'selected'" : "notitle"));
            if (plotWeighted) {
                pw.println(", \\");
                pw.println("     '" + fileNameRoot + ".txt' u ($1+" + (interval / 2) + "):3 w boxes fs transparent pattern 4 "
                        + "lw 1.0 lc 'dark-green' title 'weighted'");
            } else {
                pw.println();
            }
        }

        GnuplotFile histogramPlot = new GnuplotFile(scriptPath);
        histogramPlot.execute();

//        profilePlot.setOutput("png", fileNameRoot + ".png", 640, 480, false);
//        profilePlot.setFont("Arial", 20, 15, 15, 15, 10);
//        profilePlot.unsetKey();
//        profilePlot.setXlabel("Epicentral distance (deg)");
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
