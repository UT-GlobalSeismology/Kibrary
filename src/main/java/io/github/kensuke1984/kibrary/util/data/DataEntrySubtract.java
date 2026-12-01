package io.github.kensuke1984.kibrary.util.data;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashSet;
import java.util.Set;
import org.apache.commons.cli.CommandLine;
import org.apache.commons.cli.Option;
import org.apache.commons.cli.Options;
import org.apache.commons.cli.ParseException;
import io.github.kensuke1984.kibrary.Summon;
import io.github.kensuke1984.kibrary.util.DatasetAid;

/**
 * Removes {@link DataEntry}s of a {@link DataEntryListFile} from those of another.
 *
 * @since 2026/12/1
 * @author AI by otsuru
 */
public class DataEntrySubtract {

    /**
     * Removes {@link DataEntry}s of a {@link DataEntryListFile} from those of another.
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
        options.addOption(Option.builder("a").longOpt("original").hasArg().argName("originalDataEntryFile").required()
                .desc("Path of original data entry list file.").build());
        options.addOption(Option.builder("b").longOpt("subtract").hasArg().argName("subtractDataEntryFile").required()
                .desc("Path of data entry list file to be subtracted.").build());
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
        Path originalPath = Paths.get(cmdLine.getOptionValue("a"));
        Path subtractPath = Paths.get(cmdLine.getOptionValue("b"));
        String fileTag = cmdLine.hasOption("T") ? cmdLine.getOptionValue("T") : null;
        boolean appendFileDate = !cmdLine.hasOption("O");
        Path outputPath = DatasetAid.generateOutputFilePath(Paths.get(""), "dataEntry", fileTag, appendFileDate, null, ".lst");

        Set<DataEntry> originalEntrySet = DataEntryListFile.readAsSet(originalPath);
        Set<DataEntry> subtractEntrySet = DataEntryListFile.readAsSet(subtractPath);

        Set<DataEntry> outEntrySet = new HashSet<>();
        for (DataEntry entry : originalEntrySet) {
            if (!subtractEntrySet.contains(entry)) {
                outEntrySet.add(entry);
            }
        }

        DataEntryListFile.writeFromSet(outEntrySet, outputPath);
    }

}
