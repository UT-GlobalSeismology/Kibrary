package io.github.kensuke1984.kibrary.util.data;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.format.DateTimeFormatter;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.apache.commons.cli.CommandLine;
import org.apache.commons.cli.Option;
import org.apache.commons.cli.OptionGroup;
import org.apache.commons.cli.Options;
import org.apache.commons.cli.ParseException;
import io.github.kensuke1984.kibrary.Summon;
import io.github.kensuke1984.kibrary.timewindow.TimeWindowData;
import io.github.kensuke1984.kibrary.timewindow.TimeWindowDataFile;
import io.github.kensuke1984.kibrary.util.DatasetAid;
import io.github.kensuke1984.kibrary.util.EventFolder;
import io.github.kensuke1984.kibrary.util.GadgetAid;
import io.github.kensuke1984.kibrary.util.InformationFileReader;
import io.github.kensuke1984.kibrary.util.globalcmt.GlobalCMTID;
import io.github.kensuke1984.kibrary.util.sac.WaveformType;
import io.github.kensuke1984.kibrary.waveform.BasicID;
import io.github.kensuke1984.kibrary.waveform.BasicIDFile;

/**
 * File containing list of events. See {@link GlobalCMTID}.
 * <p>
 * Each line: globalCMTID, latitude, longitude, radius.
 * <p>
 * Only the globalCMTID is the part used to convey data;
 * the rest of the information is just for the users to see.
 * <p>
 * When the number of records for each event is written, it is appended at the end of each line,
 * and the lines are sorted in descending order of the number of records.
 *
 * @since 2016/11/28
 * @author Anselme
 *
 * @version 2022/4/22 Renamed & moved from statistics.EventInformationFile to util.data.EventListFile.
 * @author otsuru
 */
public class EventListFile {
    private EventListFile() {}

    /**
     * Writes an event list file given a set of {@link GlobalCMTID}s.
     * @param eventSet (Set of {@link GlobalCMTID}) Events.
     * @param outputPath (Path) Output file.
     * @param options (OpenOption...) Options for write.
     * @throws IOException if an I/O error occurs
     */
    public static void write(Set<GlobalCMTID> eventSet, Path outputPath, OpenOption... options) throws IOException {
        write(eventSet, null, false, outputPath, options);
    }

    /**
     * Writes an event list file given a set of {@link GlobalCMTID}s.
     * When the number of records for each event is given, it is written at the end of each line,
     * and events are sorted in descending order of it. Otherwise, events are sorted in natural order.
     * @param eventSet (Set of {@link GlobalCMTID}) Events.
     * @param recordNumMap (Map of {@link GlobalCMTID} to Long) Number of records for each event.
     *          Events not included are regarded as having 0 records. Set null to not write it.
     * @param fullInfo (boolean) Whether to write full information of events.
     * @param outputPath (Path) Output file.
     * @param options (OpenOption...) Options for write.
     * @throws IOException if an I/O error occurs
     *
     * @author AI by otsuru
     * @since 2026/12/3
     */
    public static void write(Set<GlobalCMTID> eventSet, Map<GlobalCMTID, Long> recordNumMap, boolean fullInfo,
            Path outputPath, OpenOption... options) throws IOException {
        DatasetAid.printNumOutput(eventSet.size(), "event", "events", outputPath);

        Comparator<GlobalCMTID> comparator = (recordNumMap != null)
                ? Comparator.comparing((GlobalCMTID event) -> recordNumMap.getOrDefault(event, 0L)).reversed()
                        .thenComparing(Comparator.naturalOrder())
                : Comparator.naturalOrder();

        try (PrintWriter pw = new PrintWriter(Files.newBufferedWriter(outputPath, options))) {
            String header = fullInfo ? "# GCMTID date time latitude longitude radius depth Mw HalfDuration"
                    : "# GCMTID latitude longitude radius depth";
            pw.println(header + (recordNumMap != null ? " numRecords" : ""));
            eventSet.stream().sorted(comparator).forEach(event -> {
                String line;
                if (fullInfo) {
                    line = event.toPaddedString()
                            + " " + event.getEventData().getCMTTime().format(DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm:ss.SS"))
                            + " " + event.getEventData().getCmtPosition().toString()
                            + " " + event.getEventData().getCmtPosition().getDepth()
                            + " " + event.getEventData().getCmt().getMw() + " " + event.getEventData().getHalfDuration();
                } else {
                    line = event.toPaddedString() + " " + event.getEventData().getCmtPosition().toString()
                            + " " + event.getEventData().getCmtPosition().getDepth();
                }
                if (recordNumMap != null) line += " " + recordNumMap.getOrDefault(event, 0L);
                pw.println(line);
            });
        }
    }

    /**
     * Reads an event list file. Only the GlobalCMTID is read in; other information is ignored.
     * @param inputPath (Path) Event information file.
     * @return (<b>unmodifiable</b> Set of {@link GlobalCMTID}) Events.
     * @throws IOException if an I/O error occurs
     *
     * @author otsuru
     * @since 2022/2/5
     */
    public static Set<GlobalCMTID> read(Path inputPath) throws IOException {
        Set<GlobalCMTID> eventSet = new HashSet<>();
        InformationFileReader reader = new InformationFileReader(inputPath, true);
        while (reader.hasNext()) {
            String[] parts = reader.next().split("\\s+");
            GlobalCMTID event = new GlobalCMTID(parts[0]);
            if (!eventSet.add(event))
                throw new RuntimeException("There is duplication of " + event + " in " + inputPath + ".");
        }

        DatasetAid.printNumInput(eventSet.size(), "event", "events", inputPath);
        return Collections.unmodifiableSet(eventSet);
    }


    ////////////////////////////////////////////////////////////////////////////////////////////////////////////////////

    /**
     * Reads event information from an input source
     * and creates an event list file under the working folder.
     * The input source may be SAC files in event directories under a dataset folder,
     * a time window file, or a basic ID file.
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
        inputOption.addOption(Option.builder("d").longOpt("dataset").hasArg().argName("datasetFolder")
                .desc("Use dataset folder containing event folders as input.").build());
        inputOption.addOption(Option.builder("e").longOpt("entry").hasArg().argName("dataEntryFile")
                .desc("Use data entry file as input.").build());
        inputOption.addOption(Option.builder("t").longOpt("timeWindow").hasArg().argName("timeWindowFile")
                .desc("Use time window file as input.").build());
        inputOption.addOption(Option.builder("b").longOpt("basic").hasArg().argName("basicFolder")
                .desc("Use basic waveform folder as input.").build());
        options.addOptionGroup(inputOption);

        // option
        options.addOption(Option.builder("f").longOpt("full")
                .desc("Write full information of events in output file.").build());
        options.addOption(Option.builder("r").longOpt("record")
                .desc("Write number of records for each event in output file, sorted in descending order of it.").build());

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
     */
    public static void run(CommandLine cmdLine) throws IOException {
        String fileTag = cmdLine.hasOption("T") ? cmdLine.getOptionValue("T") : null;
        boolean appendFileDate = !cmdLine.hasOption("O");
        Path outputPath = DatasetAid.generateOutputFilePath(Paths.get(""), "event", fileTag, appendFileDate, null, ".lst");
        boolean writeRecordNum = cmdLine.hasOption("r");

        Set<GlobalCMTID> eventSet;
        // number of records for each event; filled only when writeRecordNum is true
        Map<GlobalCMTID, Long> recordNumMap = new HashMap<>();
        if (cmdLine.hasOption("d")) {
            Path datasetPath = Paths.get(cmdLine.getOptionValue("d"));
            eventSet = DatasetAid.globalCMTIDSet(datasetPath);
            if (writeRecordNum) recordNumMap.putAll(computeRecordNumsInDataset(datasetPath));
        } else if (cmdLine.hasOption("e")) {
            Set<DataEntry> entries = DataEntryListFile.readAsSet(Paths.get(cmdLine.getOptionValue("e")));
            eventSet = entries.stream().map(DataEntry::getEvent).collect(Collectors.toSet());
            if (writeRecordNum) entries.forEach(entry -> recordNumMap.merge(entry.getEvent(), 1L, Long::sum));
        } else if (cmdLine.hasOption("t")) {
            Set<TimeWindowData> timeWindows = TimeWindowDataFile.read(Paths.get(cmdLine.getOptionValue("t")));
            eventSet = timeWindows.stream().map(TimeWindowData::getGlobalCMTID).collect(Collectors.toSet());
            if (writeRecordNum) timeWindows.forEach(timeWindow -> recordNumMap.merge(timeWindow.getGlobalCMTID(), 1L, Long::sum));
        } else if (cmdLine.hasOption("b")) {
            List<BasicID> basicIDs = BasicIDFile.read(Paths.get(cmdLine.getOptionValue("b")), false);
            eventSet = basicIDs.stream().map(BasicID::getGlobalCMTID).collect(Collectors.toSet());
            // count only observed waveforms so that each pair of observed and synthetic waveforms is counted once
            if (writeRecordNum) basicIDs.stream().filter(id -> id.getWaveformType() == WaveformType.OBS)
                    .forEach(id -> recordNumMap.merge(id.getGlobalCMTID(), 1L, Long::sum));
        } else {
            String pathString = "";
            Path inPath;
            do {
                pathString = GadgetAid.readInputDialogOrLine("Input folder?", pathString);
                if (pathString == null || pathString.isEmpty()) return;
                inPath = Paths.get(pathString);
            } while (!Files.exists(inPath) || !Files.isDirectory(inPath));
            eventSet = DatasetAid.globalCMTIDSet(inPath);
            if (writeRecordNum) recordNumMap.putAll(computeRecordNumsInDataset(inPath));
        }

        if (!DatasetAid.checkNum(eventSet.size(), "event", "events")) return;

        write(eventSet, writeRecordNum ? recordNumMap : null, cmdLine.hasOption("f"), outputPath);
    }

    /**
     * Counts the number of records for each event in a dataset folder.
     * Observed and synthetic SAC files with the same observer and component are counted as one record.
     * @param datasetPath (Path) Dataset folder containing event folders.
     * @return (Map of {@link GlobalCMTID} to Long) Number of records for each event.
     * @throws IOException if an I/O error occurs
     *
     * @author AI by otsuru
     * @since 2026/12/3
     */
    private static Map<GlobalCMTID, Long> computeRecordNumsInDataset(Path datasetPath) throws IOException {
        Map<GlobalCMTID, Long> recordNumMap = new HashMap<>();
        for (EventFolder eventFolder : DatasetAid.eventFolderSet(datasetPath)) {
            long recordNum = eventFolder.sacFileSet().stream().filter(sacName -> sacName.isOBS() || sacName.isSYN())
                    .map(sacName -> sacName.getObserverID() + " " + sacName.getComponent()).distinct().count();
            recordNumMap.put(eventFolder.getGlobalCMTID(), recordNum);
        }
        return recordNumMap;
    }

}
