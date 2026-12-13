package fbsdb;

import com.sun.jna.*;
import com.sun.jna.platform.win32.User32;
import com.sun.jna.platform.win32.WinDef.*;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.win32.StdCallLibrary;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Predicate;

/** Drive only the isolated desktop process launched by test-java-templates.ps1. */
public final class PackagedTemplateDialogs {
    interface Messages extends StdCallLibrary {
        long SendMessageW(HWND window,int message,long wParam,Pointer data);
    }
    static final Messages messages=Native.load("user32",Messages.class);
    static final User32 api=User32.INSTANCE;
    static String text(HWND window) {
        try(var buffer=new Memory(8192)){
            buffer.clear();
            messages.SendMessageW(window,13,4096,buffer);
            return buffer.getWideString(0);
        }
    }
    static void fill(HWND window,String value) {
        try(var buffer=new Memory((value.length()+1L)*2)){
            buffer.setWideString(0,value);
            messages.SendMessageW(window,12,0,buffer);
            if(!value.equals(text(window)))throw new AssertionError("Input did not accept value");
        }
    }
    static String kind(HWND window) {
        char[] value=new char[128];
        api.GetClassName(window,value,value.length);
        return Native.toString(value);
    }
    static HWND find(int pid,HWND parent,Predicate<HWND> match)throws Exception {
        Set<String> seen=new HashSet<>();
        for(int i=0;i<120;i++){
            List<HWND> windows=new ArrayList<>();
            if(parent==null)api.EnumWindows((w,p)->windows.add(w),null);
            else api.EnumChildWindows(parent,(w,p)->windows.add(w),null);
            for(HWND w:windows) {
                var id=new IntByReference();
                api.GetWindowThreadProcessId(w,id);
                if(id.getValue()!=pid||!api.IsWindowVisible(w))continue;
                seen.add(kind(w)+(parent==null?" "+text(w):""));
                if(match.test(w))return w;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Missing dialog or control. Classes: "+seen);
    }
    public static void main(String[] args)throws Exception {
        int pid=Integer.parseInt(args[0]);
        Path parent=Path.of(args[1]).toRealPath();
        String name=args[2];
        HWND picker=find(pid,null,w->kind(w).equals("#32770")&&text(w).equals("Choose parent folder for new workspace"));
        HWND folder=find(pid,picker,w->kind(w).equalsIgnoreCase("Edit")&&api.IsWindowEnabled(w));
        fill(folder,parent.toString());
        api.PostMessage(picker,0x111,new WPARAM(1),new LPARAM(0));
        // Typing a path can navigate into the folder before the picker accepts it.
        Thread.sleep(900);
        if(api.IsWindowVisible(picker)&&text(picker).equals("Choose parent folder for new workspace")) {
            if(api.IsWindowVisible(folder))fill(folder,"");
            api.PostMessage(picker,0x111,new WPARAM(1),new LPARAM(0));
        }
        HWND dialog=find(pid,null,w->text(w).equals("Create SQL workspace"));
        find(pid,dialog,w->text(w).equals("Parent folder: "+parent.toString().replace("&","&&")));
        HWND input=find(pid,dialog,w->kind(w).equalsIgnoreCase("Edit")&&text(w).equals("sql-workspace"));
        fill(input,name);
        HWND create=find(pid,dialog,w->text(w).equals("Create workspace")&&api.IsWindowEnabled(w));
        api.PostMessage(create,0xf5,new WPARAM(0),new LPARAM(0)); // BM_CLICK
    }
}
