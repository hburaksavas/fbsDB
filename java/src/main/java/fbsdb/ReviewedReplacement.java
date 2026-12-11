package fbsdb;

import java.io.IOException;
import java.nio.file.*;
import java.util.Arrays;
import com.sun.jna.*;
import com.sun.jna.platform.win32.*;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.win32.*;

/** Checks the reviewed bytes while Windows denies writers, then publishes a complete file. */
final class ReviewedReplacement {
    interface WindowsFiles extends StdCallLibrary {
        WindowsFiles INSTANCE=Native.load("kernel32",WindowsFiles.class,W32APIOptions.UNICODE_OPTIONS);
        boolean ReplaceFile(String target,String replacement,String backup,int flags,Pointer exclude,Pointer reserved);
    }
    static void apply(Path path,byte[] original,byte[] updated)throws IOException {
        Path temp=Files.createTempFile(path.getParent(),".fbsdb-replace-",".tmp");
        try {
            Files.write(temp,updated);
            if(System.getProperty("os.name").startsWith("Windows")) {
                var kernel=Kernel32.INSTANCE;var handle=kernel.CreateFile(path.toString(),WinNT.GENERIC_READ,WinNT.FILE_SHARE_READ|WinNT.FILE_SHARE_DELETE,null,WinNT.OPEN_EXISTING,WinNT.FILE_ATTRIBUTE_NORMAL,null);
                if(WinBase.INVALID_HANDLE_VALUE.equals(handle))throw new IOException("Cannot lock file for replacement (Windows "+kernel.GetLastError()+").");
                try {
                    byte[] bytes=new byte[original.length+1];var count=new IntByReference();if(!kernel.ReadFile(handle,bytes,bytes.length,count,null))throw new IOException("Cannot read locked file (Windows "+kernel.GetLastError()+").");
                    if(count.getValue()!=original.length||!Arrays.equals(original,Arrays.copyOf(bytes,count.getValue())))throw new IOException("File changed since preview.");
                    if(!WindowsFiles.INSTANCE.ReplaceFile(path.toString(),temp.toString(),null,0,null,null))throw new IOException("Cannot replace file (Windows "+kernel.GetLastError()+").");
                } finally {kernel.CloseHandle(handle);}
            } else {
                try(var channel=java.nio.channels.FileChannel.open(path,StandardOpenOption.READ,StandardOpenOption.WRITE);var lock=channel.lock()) {
                    if(!Arrays.equals(Files.readAllBytes(path),original))throw new IOException("File changed since preview.");
                    Files.move(temp,path,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
                }
            }
        } finally {Files.deleteIfExists(temp);}
    }
}
