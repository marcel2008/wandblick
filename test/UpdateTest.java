import media.btgn.wandblick.UpdateInfo;
import java.io.File;
import java.nio.file.*;

/** args: base address of a server that serves good/, badsum/, badjson/ and the expected APK */
public class UpdateTest {
    public static void main(String[] a) throws Exception {
        String base = a[0];
        File out = File.createTempFile("wandblick", ".apk");
        for (String address : new String[]{base + "/latest/", base + "/good", base + "/good/", base + "/good/version.json"}) {
            UpdateInfo u = UpdateInfo.fetch(address);
            u.download(out);
            boolean same = java.util.Arrays.equals(Files.readAllBytes(out.toPath()), Files.readAllBytes(Paths.get(a[1])));
            System.out.println((same ? "OK    " : "FAIL  ") + address + " -> " + u.versionName + " (" + u.versionCode + ") " + u.notes);
        }
        for (String bad : new String[]{"badsum", "badjson", "missing"}) {
            try {
                UpdateInfo.fetch(base + "/" + bad).download(out);
                System.out.println("FAIL  " + bad + " accepted");
            } catch (java.io.IOException e) {
                System.out.println("OK    " + bad + " rejected: " + e.getMessage() + ", file kept: " + (bad.equals("badsum") && out.exists()));
            }
        }
    }
}
