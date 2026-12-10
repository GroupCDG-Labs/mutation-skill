import java.io.*;
import java.nio.file.*;

/**
 * Record a mutant as equivalent.
 *
 * Usage: java Equivalent.java <csv-file> <n>
 *
 *   <csv-file>  path to the prioritised.csv file printed in the pitest output
 *   <n>         the mutant's priority value from the pitest output
 *
 * Copies line <n> of the CSV into a file named <n>equivalent.patch alongside it.
 * Recording the same mutant twice is a no-op.
 *
 * Exit codes:
 *   0  success
 *   1  bad arguments
 *   2  fatal error
 */
public class Equivalent {

    public static void main(String[] args) {
        if (args.length != 2) {
            System.err.println("Usage: java Equivalent.java <csv-file> <n>");
            System.exit(1);
            return;
        }

        int n;
        try {
            n = Integer.parseInt(args[1]);
        } catch (NumberFormatException e) {
            n = -1;
        }
        if (n < 0) {
            System.err.println("ERROR: <n> must be a non-negative integer");
            System.exit(1);
            return;
        }

        Path csvFile;
        try {
            csvFile = Path.of(args[0]).toAbsolutePath().normalize();
        } catch (InvalidPathException e) {
            System.err.println("ERROR: <csv-file> is not a valid path");
            System.exit(1);
            return;
        }
        if (!Files.isRegularFile(csvFile)) {
            System.err.println("ERROR: no CSV file at " + csvFile);
            System.exit(2);
            return;
        }

        String csvLine;
        try (var lines = Files.lines(csvFile)) {
            csvLine = lines.skip(n).findFirst().orElse(null);
        } catch (IOException | UncheckedIOException e) {
            System.err.println("ERROR: cannot read CSV file " + csvFile);
            System.exit(2);
            return;
        }
        if (csvLine == null) {
            System.err.println("ERROR: CSV file has no line at index " + n);
            System.exit(2);
            return;
        }

        Path patchFile = csvFile.getParent().resolve(n + "equivalent.patch");
        try {
            if (Files.exists(patchFile, LinkOption.NOFOLLOW_LINKS)) {
                if (Files.isRegularFile(patchFile, LinkOption.NOFOLLOW_LINKS)
                        && Files.readString(patchFile).equals(csvLine)) {
                    System.out.println("Mutant " + n + " is already recorded as equivalent in " + patchFile);
                    return;
                }
                System.err.println("ERROR: " + patchFile + " already exists with different content; not overwriting it");
                System.exit(2);
                return;
            }
            Files.writeString(patchFile, csvLine, StandardOpenOption.CREATE_NEW);
            System.out.println("Recorded mutant " + n + " as equivalent in " + patchFile);
        } catch (IOException e) {
            System.err.println("ERROR: cannot write " + patchFile);
            System.exit(2);
        }
    }
}
