import java.io.Console;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Decrypts a Privacy Guardian encrypted report (.pgreport) on a computer. Uses only the JDK (11+), no libraries.
 *
 *   java DecryptReport.java report.pgreport              (asks for the password, prints the JSON report)
 *   java DecryptReport.java report.pgreport out.json     (writes the JSON report to out.json)
 *
 * For scripted tests the password can be given in the PG_REPORT_PASSWORD environment variable.
 * Format: line 1 = JSON header (also the GCM associated data), line 2 = hex(ciphertext || 16-byte tag).
 */
public class DecryptReport {
    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.err.println("Usage: java DecryptReport.java <file.pgreport> [output.json]");
            System.exit(2);
        }
        String[] lines = Files.readString(Path.of(args[0]), StandardCharsets.UTF_8).trim().split("\n");
        if (lines.length != 2) fail("Not a Privacy Guardian encrypted report.");
        String header = lines[0].trim();
        if (!"privacy-guardian-encrypted-report".equals(field(header, "format"))) fail("Not a Privacy Guardian encrypted report.");

        char[] password;
        String env = System.getenv("PG_REPORT_PASSWORD");
        if (env != null) {
            password = env.toCharArray();
        } else {
            Console console = System.console();
            if (console == null) fail("No console to read the password; set PG_REPORT_PASSWORD.");
            password = console.readPassword("Password: ");
        }

        PBEKeySpec spec = new PBEKeySpec(password, unhex(field(header, "salt")), Integer.parseInt(field(header, "iterations")), 256);
        byte[] key = SecretKeyFactory.getInstance(field(header, "kdf")).generateSecret(spec).getEncoded();
        spec.clearPassword();
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, unhex(field(header, "iv"))));
        cipher.updateAAD(header.getBytes(StandardCharsets.UTF_8));
        byte[] plain;
        try {
            plain = cipher.doFinal(unhex(lines[1].trim()));
        } catch (javax.crypto.AEADBadTagException e) {
            fail("Wrong password, or the file was changed.");
            return;
        }
        if (args.length > 1) {
            Files.write(Path.of(args[1]), plain);
            System.err.println("Decrypted report written to " + args[1]);
        } else {
            System.out.println(new String(plain, StandardCharsets.UTF_8));
        }
    }

    private static String field(String header, String name) {
        Matcher m = Pattern.compile("\"" + name + "\":\"?([^\",}]*)").matcher(header);
        if (!m.find()) fail("Missing " + name + " in header.");
        return m.group(1);
    }

    private static byte[] unhex(String s) {
        byte[] out = new byte[s.length() / 2];
        for (int i = 0; i < out.length; i++) out[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        return out;
    }

    private static void fail(String message) {
        System.err.println(message);
        System.exit(1);
    }
}
