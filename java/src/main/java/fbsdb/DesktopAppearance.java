package fbsdb;

import com.google.gson.*;
import com.sun.jna.*;
import com.sun.jna.platform.win32.*;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.win32.StdCallLibrary;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.text.*;
import java.util.Locale;
import org.eclipse.swt.SWT;
import org.eclipse.swt.browser.Browser;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.widgets.Shell;
import static fbsdb.Contract.*;

final class DesktopAppearance {
    private interface Dwm extends StdCallLibrary {
        int DwmSetWindowAttribute(WinDef.HWND window,int key,IntByReference value,int size);
    }
    static JsonObject locale() {
        Locale format=Locale.getDefault(Locale.Category.FORMAT);
        var numbers=DecimalFormatSymbols.getInstance(format);
        String pattern=java.time.format.DateTimeFormatterBuilder.getLocalizedDateTimePattern(
            java.time.format.FormatStyle.SHORT,null,java.time.chrono.IsoChronology.INSTANCE,format);
        return object("type","system.locale","uiLanguage",Locale.getDefault(Locale.Category.DISPLAY).toLanguageTag(),
            "region",format.toLanguageTag(),"datePattern",pattern,
            "decimalSeparator",String.valueOf(numbers.getDecimalSeparator()),"thousandSeparator",String.valueOf(numbers.getGroupingSeparator()));
    }
    /** Colors of a theme, or null for an unknown name. */
    static JsonObject tokens(String key) throws IOException {
        try(var reader=new InputStreamReader(DesktopAppearance.class.getResourceAsStream("/themePalettes.json"),StandardCharsets.UTF_8)){
            var palette=JsonParser.parseReader(reader).getAsJsonObject().getAsJsonObject(key);
            return palette==null?null:palette.getAsJsonObject("tokens");
        }
    }
    /** The splash is shown before the workbench can say which theme it uses, so it takes the one saved last. */
    static JsonObject savedTokens() throws IOException {
        JsonObject saved=null;
        try{saved=tokens(new ConnectionStore().interfaceTheme());}
        catch(IOException|RuntimeException unreadable){/* starting the host reports unreadable settings */}
        return saved!=null?saved:tokens("default");
    }
    static JsonObject theme(String key) {
        try{
            var tokens=tokens(key);
            if(tokens==null)return object("type","ui.theme","error","Choose a supported interface theme.");
            return object("type","ui.theme","theme",key,"background",tokens.get("--bg"),
                "foreground",tokens.get("--foreground"),"accent",tokens.get("--accent"),"nativeTheme",key.equals("light")?"Light":"Dark");
        }catch(IOException e){return object("type","ui.theme","error",e.getMessage());}
    }
    static void apply(Shell shell,Browser browser,String cmd,JsonObject data,JsonObject theme) {
        var hwnd=new WinDef.HWND(new Pointer(shell.handle));
        switch(cmd) {
            case "ui.requestAttention" -> {
                if(shell.getDisplay().getActiveShell()==shell)return;
                var info=new WinUser.FLASHWINFO();
                info.cbSize=info.size();info.hWnd=hwnd;info.dwFlags=14;
                User32.INSTANCE.FlashWindowEx(info);
            }
            case "ui.setTaskbarProgress" -> {
                var bar=shell.getDisplay().getSystemTaskBar();
                if(bar==null)return;
                var item=bar.getItem(shell);
                if(item==null)return;
                String state=text(data,"state","none");
                if(state.equals("error"))item.setProgress(100);
                item.setProgressState(switch(state){case "indeterminate"->SWT.INDETERMINATE;case "error"->SWT.ERROR;default->SWT.DEFAULT;});
            }
            case "ui.setTheme" -> {
                int rgb=Integer.decode(text(theme,"background","#10151d"));
                var bg=new Color(shell.getDisplay(),rgb>>16,rgb>>8&255,rgb&255);
                shell.setBackground(bg);browser.setBackground(bg);
                var dwm=Native.load("dwmapi",Dwm.class);
                dwm.DwmSetWindowAttribute(hwnd,20,new IntByReference("Dark".equals(text(theme,"nativeTheme",""))?1:0),4);
                dwm.DwmSetWindowAttribute(hwnd,35,new IntByReference(Integer.reverseBytes(rgb)>>>8),4);
            }
        }
    }
}
