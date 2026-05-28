import java.io.*;
import java.nio.file.*;

/**
 * Create a patch file alongside a given file, populated from a CSV.
 *
 * Usage: java Equivalent.java <csv-file> <n>
 *
 * Marks mutant <n> as equivalent
 *
 * Exit codes:
 *   0  success
 *   1  bad arguments
 *   2  fatal error
 */
public class Equivalent {

    public static void main(String[] args) {
 
        int n = 0;
        try {
            n = Integer.parseInt(args[1]);
        } catch (NumberFormatException e) {
            System.err.println("ERROR: <n> must be an integer, got: " + args[1]);
            System.exit(1);
            return;
        }

        Path csvFile = Path.of(args[0]).toAbsolutePath().normalize();
        String csvLine;
        try (var lines = Files.lines(csvFile)) {
            csvLine = lines.skip(n).findFirst().orElse(null);
        } catch (IOException e) {
            System.err.println("ERROR: cannot read CSV file: " + e.getMessage());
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
                Files.createFile(patchFile);
                Files.writeString(patchFile, csvLine);
    
            } catch (IOException e) {
                System.err.println("ERROR: " + e.getMessage());
                System.exit(2);
            }
        }
    }

