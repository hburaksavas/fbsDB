package fbsdb;

import com.sun.jna.platform.win32.WinDef.*;

/** Send a native close request only to the named secondary shell of this test process. */
public final class CloseTestWindow {
    public static void main(String[] args)throws Exception {
        int pid=Integer.parseInt(args[0]);
        String title="fbsDB — Window "+Integer.parseInt(args[1]);
        var shell=PackagedTemplateDialogs.find(pid,null,w->title.equals(PackagedTemplateDialogs.text(w)));
        PackagedTemplateDialogs.api.PostMessage(shell,0x0010,new WPARAM(0),new LPARAM(0));
    }
}
