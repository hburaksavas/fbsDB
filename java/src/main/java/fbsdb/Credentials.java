package fbsdb;

import com.sun.jna.platform.win32.Crypt32Util;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;

/** Current-user DPAPI; wire-compatible with the previous Windows credential blobs. */
final class Credentials {
    private final Path directory;
    Credentials(Path directory) { this.directory=directory; }
    private Path file(String id) {
        try { return directory.resolve(HexFormat.of().withUpperCase().formatHex(MessageDigest.getInstance("SHA-256").digest(id.toUpperCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8)))+".bin"); }
        catch(NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    String[] read(String id) {
        Path file=file(id);
        if(!Files.exists(file))return null;
        byte[] plaintext=null;
        try {
            plaintext=Crypt32Util.cryptUnprotectData(Files.readAllBytes(file));
            String[] pair=new String(plaintext,StandardCharsets.UTF_8).split("\n",2);
            return pair.length==2?pair:null;
        } catch(Exception e) { return null; }
        finally { if(plaintext!=null)Arrays.fill(plaintext,(byte)0); }
    }
    void save(String id,String user,String password) throws java.io.IOException {
        Files.createDirectories(directory);
        byte[] plaintext=(user+"\n"+password).getBytes(StandardCharsets.UTF_8);
        try { ConnectionStore.atomicWrite(file(id),Crypt32Util.cryptProtectData(plaintext)); }
        finally { Arrays.fill(plaintext,(byte)0); }
    }
    void delete(String id) throws java.io.IOException { Files.deleteIfExists(file(id)); }
}
